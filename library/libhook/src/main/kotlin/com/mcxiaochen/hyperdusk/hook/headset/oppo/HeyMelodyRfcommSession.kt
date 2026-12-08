/*
 * This file is part of HyperDusk.
 *
 * HyperDusk is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * Copyright (C) 2026 HyperDusk Contributors
 */
package com.mcxiaochen.hyperdusk.hook.headset.oppo

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Bundle
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 驻留于 `com.xiaomi.bluetooth` 进程的单会话欢律蓝牙 RFCOMM 协议栈管理器。
 *
 * 设计要点：
 * - 单进程独占维护 RFCOMM Socket，系统设置与融合设备中心通过 `IMiuiHeadsetService` Binder 共享同一状态；
 * - 若检测到官方欢律 App（`com.heytap.headset`）正处于前台交互，主动退避不抢占通道；
 * - 内置 200 条脱敏十六进制报文环形缓冲区，供 `HyperDusk` App「一键提取耳机适配信息与日志」跨进程导出。
 */
object HeyMelodyRfcommSession {

    private const val MAX_LOG_ENTRIES = 200

    interface SessionEventListener {
        fun onStateUpdated(
            device: BluetoothDevice,
            model: OppoDeviceCatalog.OppoDeviceModel,
            state: HeyMelodyPacketCodec.OppoHeadsetState,
            isFirstHandshakeComplete: Boolean
        )

        fun onDisconnected(device: BluetoothDevice)
    }

    private data class CallbackRegistration(
        val binder: IBinder,
        val callbackObj: Any,
        val targetAddress: String? // null 表示全局监听
    )

    private class DeviceConnection(
        val device: BluetoothDevice,
        @Volatile var model: OppoDeviceCatalog.OppoDeviceModel
    ) {
        val address: String = runCatching { device.address.uppercase(Locale.ROOT) }.getOrDefault("")
        val state = HeyMelodyPacketCodec.OppoHeadsetState(productId = model.productId)
        val seqCounter = AtomicInteger(1)
        val running = AtomicBoolean(false)
        val handshakeNotified = AtomicBoolean(false)
        @Volatile var socket: BluetoothSocket? = null
        @Volatile var connectedUuid: UUID? = null
        @Volatile var lastConnectError: String = ""

        fun nextSeq(): Int = seqCounter.getAndIncrement() and 0xFF
    }

    private val ioExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "HyperDusk-HeyMelodyIO").apply { isDaemon = true }
    }
    private val connections = ConcurrentHashMap<String, DeviceConnection>()
    private val miuiCallbacks = CopyOnWriteArrayList<CallbackRegistration>()
    private val listeners = CopyOnWriteArrayList<SessionEventListener>()
    private val packetLogRing = ArrayDeque<String>(MAX_LOG_ENTRIES + 4)

    @Volatile
    private var appContext: Context? = null

    fun attachContext(context: Context?) {
        if (context != null && appContext == null) {
            appContext = context.applicationContext ?: context
        }
    }

    fun addListener(listener: SessionEventListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun registerMiuiCallback(callbackObj: Any?, device: BluetoothDevice?) {
        if (callbackObj == null) return
        val binder = invokeAsBinder(callbackObj) ?: return
        val targetAddr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull()
        miuiCallbacks.removeAll { it.binder == binder }
        miuiCallbacks.add(CallbackRegistration(binder, callbackObj, targetAddr))

        // 若当前已有就绪会话，立即回推一次 FIRST_INFOS 与 16 字段状态串，加速设置页秒开
        if (targetAddr != null) {
            connections[targetAddr]?.let { conn ->
                pushStateToSingleCallback(callbackObj, conn)
            }
        } else {
            connections.values.forEach { conn ->
                pushStateToSingleCallback(callbackObj, conn)
            }
        }
    }

    fun unregisterMiuiCallback(callbackObj: Any?) {
        if (callbackObj == null) return
        val binder = invokeAsBinder(callbackObj)
        miuiCallbacks.removeAll { it.callbackObj === callbackObj || (binder != null && it.binder == binder) }
    }

    fun getState(address: String?): HeyMelodyPacketCodec.OppoHeadsetState? {
        if (address.isNullOrBlank()) return null
        return connections[address.uppercase(Locale.ROOT)]?.state
    }

    fun getModel(device: BluetoothDevice?): OppoDeviceCatalog.OppoDeviceModel? {
        if (device == null) return null
        val addr = runCatching { device.address?.uppercase(Locale.ROOT) }.getOrNull()
        if (!addr.isNullOrEmpty()) {
            connections[addr]?.model?.let { return it }
        }
        return OppoDeviceCatalog.resolveDevice(device)
    }

    fun getModelByAddress(address: String?): OppoDeviceCatalog.OppoDeviceModel? {
        if (address.isNullOrBlank()) return null
        val upper = address.uppercase(Locale.ROOT)
        connections[upper]?.model?.let { return it }
        val dev = runCatching { BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(upper) }.getOrNull()
        return OppoDeviceCatalog.resolveDevice(dev)
    }

    fun isConnectedSession(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        val conn = connections[address.uppercase(Locale.ROOT)] ?: return false
        return conn.running.get() && conn.socket?.isConnected == true
    }

    /**
     * 确保目标 OPPO 耳机已建立 RFCOMM 会话（幂等）。
     */
    @SuppressLint("MissingPermission")
    fun ensureConnected(context: Context?, device: BluetoothDevice?): Boolean {
        attachContext(context)
        if (device == null) return false
        val model = OppoDeviceCatalog.resolveDevice(device) ?: return false
        val addr = runCatching { device.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return false

        val existing = connections[addr]
        if (existing != null && existing.running.get() && existing.socket?.isConnected == true) {
            pushStateToCallbacks(existing)
            return true
        }

        if (isHeyMelodyForeground(appContext)) {
            appendLog("WARN", addr, "yield RFCOMM: com.heytap.headset is in foreground")
            return false
        }

        val conn = connections.compute(addr) { _, old ->
            if (old != null && old.running.get()) old else DeviceConnection(device, model)
        } ?: return false

        if (!conn.running.compareAndSet(false, true)) {
            return true
        }

        // 预热贴图缓存
        appContext?.let { ctx ->
            OppoArtworkRepository.ensureOfficialArtworkAsync(ctx, conn.model, conn.state.colorId)
        }

        ioExecutor.execute {
            runSessionLoop(conn)
        }
        return true
    }

    fun disconnect(device: BluetoothDevice?) {
        val addr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return
        val conn = connections.remove(addr) ?: return
        conn.running.set(false)
        closeQuietly(conn.socket)
        conn.socket = null
        appendLog("INFO", addr, "session closed")
        if (device != null) {
            listeners.forEach { runCatching { it.onDisconnected(device) } }
        }
    }

    // ==================== 控制命令下发 ====================

    fun setAncMode(device: BluetoothDevice?, miuiAncMode: Int): Boolean {
        val addr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return false
        val conn = connections[addr] ?: run {
            ensureConnected(appContext, device)
            connections[addr]
        } ?: return false

        val oppoTop = HeyMelodyPacketCodec.miuiAncModeToOppoTopIndex(miuiAncMode)
        conn.state.miuiAncMode = miuiAncMode
        conn.state.miuiAncLevelHex = when (miuiAncMode) {
            HeyMelodyPacketCodec.MIUI_ANC_ON -> HeyMelodyPacketCodec.oppoSubToMiuiAncHex(conn.state.oppoAncSubIndex)
            HeyMelodyPacketCodec.MIUI_ANC_TRANSPARENT -> "0200"
            else -> "0000"
        }
        val ok = sendPacket(conn, HeyMelodyPacketCodec.buildSetAncTopMode(conn.nextSeq(), oppoTop))
        pushStateToCallbacks(conn)
        notifyStateListeners(conn, firstHandshake = false)
        return ok
    }

    fun setAncLevel(device: BluetoothDevice?, levelHex: String): Boolean {
        val addr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return false
        val conn = connections[addr] ?: return false

        val subIdx = HeyMelodyPacketCodec.miuiAncHexToOppoSubIndex(levelHex)
        when {
            levelHex.startsWith("01") -> {
                conn.state.miuiAncMode = HeyMelodyPacketCodec.MIUI_ANC_ON
                conn.state.oppoAncSubIndex = subIdx
                conn.state.miuiAncLevelHex = levelHex
                sendPacket(conn, HeyMelodyPacketCodec.buildSetAncTopMode(conn.nextSeq(), 1))
                sendPacket(conn, HeyMelodyPacketCodec.buildSetAncSubLevel(conn.nextSeq(), subIdx))
            }
            levelHex.startsWith("02") -> {
                conn.state.miuiAncMode = HeyMelodyPacketCodec.MIUI_ANC_TRANSPARENT
                conn.state.miuiAncLevelHex = "0200"
                sendPacket(conn, HeyMelodyPacketCodec.buildSetAncTopMode(conn.nextSeq(), 2))
            }
            else -> {
                conn.state.miuiAncMode = HeyMelodyPacketCodec.MIUI_ANC_OFF
                conn.state.miuiAncLevelHex = "0000"
                sendPacket(conn, HeyMelodyPacketCodec.buildSetAncTopMode(conn.nextSeq(), 0))
            }
        }
        pushStateToCallbacks(conn)
        notifyStateListeners(conn, firstHandshake = false)
        return true
    }

    fun setFeatureSwitch(device: BluetoothDevice?, featureId: Int, enabled: Boolean): Boolean {
        val addr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return false
        val conn = connections[addr] ?: return false
        when (featureId) {
            HeyMelodyPacketCodec.FEATURE_ID_WEAR_DETECTION -> conn.state.wearDetectEnabled = enabled
            HeyMelodyPacketCodec.FEATURE_ID_GAME_MODE -> conn.state.gameModeEnabled = enabled
            HeyMelodyPacketCodec.FEATURE_ID_DUAL_CONNECT -> conn.state.dualConnectEnabled = enabled
            HeyMelodyPacketCodec.FEATURE_ID_HIGH_QUALITY_AUDIO -> conn.state.hiResEnabled = enabled
        }
        val ok = sendPacket(conn, HeyMelodyPacketCodec.buildSetFeatureSwitch(conn.nextSeq(), featureId, enabled))
        pushStateToCallbacks(conn)
        return ok
    }

    fun setEqualizerMode(device: BluetoothDevice?, eqModeIndex: Int): Boolean {
        val addr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return false
        val conn = connections[addr] ?: return false
        conn.state.eqModeIndex = eqModeIndex
        val ok = sendPacket(conn, HeyMelodyPacketCodec.buildSetEqualizerMode(conn.nextSeq(), eqModeIndex))
        pushStateToCallbacks(conn)
        return ok
    }

    /**
     * 小米触控手势 `setFunKey(type, keyHexInt, device)` 映射至欢律 `0x0402`：
     * `keyHexInt` 高字节表示动作（`01`=长按, `02`=双击, `03`=三击），中字节左耳功能，低字节右耳功能（`0xFF` 表示不改）。
     */
    fun setXiaomiFunKey(device: BluetoothDevice?, keyConfigInt: Int): Boolean {
        val addr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return false
        val conn = connections[addr] ?: return false
        val miuiAction = (keyConfigInt ushr 16) and 0xFF
        val leftFn = (keyConfigInt ushr 8) and 0xFF
        val rightFn = keyConfigInt and 0xFF

        val oppoAction = when (miuiAction) {
            0x01 -> 6 // 长按
            0x02 -> 2 // 双击
            0x03 -> 3 // 三击
            else -> return false
        }

        fun miuiFnToOppoFn(miuiFn: Int): Int = when (miuiFn) {
            0x01 -> 1 // 语音助手
            0x02 -> 2 // 播放/暂停
            0x03, 0x04 -> 10 // 降噪控制切换
            0x05 -> 3 // 上一首
            0x06 -> 4 // 下一首
            else -> 0 // 无操作
        }

        var ok = false
        if (leftFn != 0xFF) {
            ok = sendPacket(
                conn,
                HeyMelodyPacketCodec.buildSetKeyFunction(conn.nextSeq(), 1, 1, oppoAction, miuiFnToOppoFn(leftFn))
            ) || ok
        }
        if (rightFn != 0xFF) {
            ok = sendPacket(
                conn,
                HeyMelodyPacketCodec.buildSetKeyFunction(conn.nextSeq(), 2, 1, oppoAction, miuiFnToOppoFn(rightFn))
            ) || ok
        }
        return ok
    }

    fun setFindEarbuds(address: String?, play: Boolean): Boolean {
        if (address.isNullOrBlank()) return false
        val conn = connections[address.uppercase(Locale.ROOT)] ?: return false
        conn.state.findRinging = play
        return sendPacket(conn, HeyMelodyPacketCodec.buildSetFindDevice(conn.nextSeq(), play))
    }

    fun refreshDeviceStatus(device: BluetoothDevice?) {
        val addr = runCatching { device?.address?.uppercase(Locale.ROOT) }.getOrNull() ?: return
        val conn = connections[addr] ?: run {
            ensureConnected(appContext, device)
            return
        }
        pushStateToCallbacks(conn)
        ioExecutor.execute {
            sendPacket(conn, HeyMelodyPacketCodec.buildQueryBattery(conn.nextSeq()))
            sendPacket(conn, HeyMelodyPacketCodec.buildQueryNoiseReduction(conn.nextSeq()))
        }
    }

    // ==================== RFCOMM 读写循环 ====================

    @SuppressLint("MissingPermission")
    private fun runSessionLoop(conn: DeviceConnection) {
        val addr = conn.address
        val candidateUuids = linkedSetOf(
            conn.model.rfcommUuid,
            OppoDeviceCatalog.UUID_HEYMELODY_PRIMARY,
            OppoDeviceCatalog.UUID_HEYMELODY_LEGACY
        )
        var connectedSocket: BluetoothSocket? = null
        var activeUuid: UUID? = null

        runCatching { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() }

        for (uuid in candidateUuids) {
            if (!conn.running.get()) break
            val sock = tryConnectSocket(conn.device, uuid, addr)
            if (sock != null) {
                connectedSocket = sock
                activeUuid = uuid
                break
            }
        }

        if (connectedSocket == null) {
            conn.running.set(false)
            appendLog("ERR", addr, "all RFCOMM UUID attempts failed: ${conn.lastConnectError}")
            return
        }

        conn.socket = connectedSocket
        conn.connectedUuid = activeUuid
        appendLog("INFO", addr, "RFCOMM connected via $activeUuid (${conn.model.name})")

        val decoder = HeyMelodyPacketCodec.FrameStreamDecoder()
        try {
            // 欢律标准握手与全量状态拉取序列
            performInitialHandshake(conn)

            val input = connectedSocket.inputStream
            val readBuf = ByteArray(1024)
            while (conn.running.get() && connectedSocket.isConnected) {
                val n = input.read(readBuf)
                if (n < 0) break
                if (n == 0) continue
                appendLog("RX", addr, HeyMelodyPacketCodec.toHex(readBuf.copyOf(n), 48))

                val packets = decoder.feed(readBuf, n)
                var anyChanged = false
                for (pkt in packets) {
                    val prevPid = conn.state.productId
                    val prevColor = conn.state.colorId
                    if (HeyMelodyPacketCodec.applyIncomingPacket(pkt, conn.state, conn.model.batteryRadix)) {
                        anyChanged = true
                    }
                    // 若握手返回真实 productId，自动将通用兜底机型升级为精确白名单机型
                    if (conn.state.productId.isNotEmpty() && conn.state.productId != prevPid) {
                        OppoDeviceCatalog.bindAddressProductId(addr, conn.state.productId)
                        OppoDeviceCatalog.findByProductId(conn.state.productId)?.let { exact ->
                            conn.model = exact
                            appendLog("INFO", addr, "identified exact model: ${exact.name} (${exact.productId})")
                        }
                    }
                    if (conn.state.colorId != prevColor || conn.state.productId != prevPid) {
                        OppoArtworkRepository.updateActiveColor(conn.model.productId, conn.state.colorId)
                        appContext?.let { ctx ->
                            OppoArtworkRepository.ensureOfficialArtworkAsync(ctx, conn.model, conn.state.colorId) {
                                pushStateToCallbacks(conn)
                            }
                        }
                    }
                }

                if (anyChanged || !conn.handshakeNotified.get()) {
                    val isFirst = conn.state.leftBattery.isValid ||
                        conn.state.rightBattery.isValid ||
                        conn.state.boxBattery.isValid
                    val fireFirst = isFirst && conn.handshakeNotified.compareAndSet(false, true)
                    pushStateToCallbacks(conn)
                    notifyStateListeners(conn, firstHandshake = fireFirst)
                }
            }
        } catch (t: Throwable) {
            appendLog("INFO", addr, "RFCOMM read loop ended: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            conn.running.set(false)
            closeQuietly(connectedSocket)
            conn.socket = null
            connections.remove(addr, conn)
            listeners.forEach { runCatching { it.onDisconnected(conn.device) } }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryConnectSocket(device: BluetoothDevice, uuid: UUID, addr: String): BluetoothSocket? {
        // 优先使用免配对弹窗的 Insecure RFCOMM，失败再回退 Secure RFCOMM
        val builders = listOf<() -> BluetoothSocket>(
            { device.createInsecureRfcommSocketToServiceRecord(uuid) },
            { device.createRfcommSocketToServiceRecord(uuid) }
        )
        for ((idx, builder) in builders.withIndex()) {
            var s: BluetoothSocket? = null
            try {
                s = builder()
                s.connect()
                if (s.isConnected) return s
            } catch (t: Throwable) {
                connErrorRecord(addr, "${if (idx == 0) "insecure" else "secure"}($uuid): ${t.message}")
                closeQuietly(s)
            }
        }
        return null
    }

    private fun connErrorRecord(addr: String, msg: String) {
        connections[addr]?.lastConnectError = msg
    }

    private fun performInitialHandshake(conn: DeviceConnection) {
        val handshakePackets = listOf(
            HeyMelodyPacketCodec.buildQueryProtocolVersion(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryCapability(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryVid(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryPid(conn.nextSeq()),
            HeyMelodyPacketCodec.buildRegisterNotifications(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryColorId(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryFirmwareVersion(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryBattery(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryNoiseReduction(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryNoiseReductionDepth(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryFeatureSwitches(conn.nextSeq()),
            HeyMelodyPacketCodec.buildQueryEqualizer(conn.nextSeq())
        )
        for (pkt in handshakePackets) {
            if (!sendPacket(conn, pkt)) break
            runCatching { Thread.sleep(25L) }
        }
    }

    private fun sendPacket(conn: DeviceConnection, packet: HeyMelodyPacketCodec.Packet): Boolean {
        val sock = conn.socket ?: return false
        if (!sock.isConnected) return false
        return try {
            val frame = HeyMelodyPacketCodec.encodeFrame(packet)
            synchronized(sock) {
                sock.outputStream.write(frame)
                sock.outputStream.flush()
            }
            appendLog(
                "TX",
                conn.address,
                "cmd=0x${String.format(Locale.ROOT, "%04X", packet.command)} raw=${HeyMelodyPacketCodec.toHex(frame, 48)}"
            )
            true
        } catch (t: Throwable) {
            appendLog("ERR", conn.address, "TX failed: ${t.message}")
            false
        }
    }

    // ==================== 小米回调推送与诊断快照导出 ====================

    private fun pushStateToCallbacks(conn: DeviceConnection) {
        val dead = mutableListOf<CallbackRegistration>()
        for (reg in miuiCallbacks) {
            if (!reg.binder.isBinderAlive) {
                dead.add(reg)
                continue
            }
            if (reg.targetAddress != null && !reg.targetAddress.equals(conn.address, ignoreCase = true)) {
                continue
            }
            if (!pushStateToSingleCallback(reg.callbackObj, conn)) {
                dead.add(reg)
            }
        }
        if (dead.isNotEmpty()) {
            miuiCallbacks.removeAll(dead.toSet())
        }
    }

    private fun pushStateToSingleCallback(callbackObj: Any, conn: DeviceConnection): Boolean {
        return try {
            val method = callbackObj.javaClass.getMethod("refreshStatus", String::class.java, String::class.java)
            method.isAccessible = true
            method.invoke(callbackObj, "FIRST_INFOS${conn.address}", conn.state.toXiaomiFirstInfos())
            method.invoke(callbackObj, conn.address, conn.state.toXiaomiRefreshCsv())
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun notifyStateListeners(conn: DeviceConnection, firstHandshake: Boolean) {
        for (l in listeners) {
            runCatching {
                l.onStateUpdated(conn.device, conn.model, conn.state, firstHandshake)
            }
        }
    }

    private fun invokeAsBinder(callbackObj: Any): IBinder? {
        if (callbackObj is IBinder) return callbackObj
        return runCatching {
            val m = callbackObj.javaClass.getMethod("asBinder")
            m.isAccessible = true
            m.invoke(callbackObj) as? IBinder
        }.getOrNull()
    }

    private fun isHeyMelodyForeground(context: Context?): Boolean {
        if (context == null) return false
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val procs = am.runningAppProcesses ?: return false
            procs.any {
                it.processName?.startsWith("com.heytap.headset") == true &&
                    it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            }
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun scanAndConnectActiveDevices(context: Context?) {
        attachContext(context)
        val ctx = appContext ?: return
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        runCatching {
            adapter.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    try {
                        for (dev in proxy.connectedDevices) {
                            if (OppoDeviceCatalog.resolveDevice(dev) != null) {
                                ensureConnected(ctx, dev)
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        runCatching { adapter.closeProfileProxy(profile, proxy) }
                    }
                }

                override fun onServiceDisconnected(profile: Int) {}
            }, BluetoothProfile.A2DP)
        }
    }

    /**
     * 生成跨进程诊断快照 Bundle（供 `MiuiBluetoothContentProvider.call("hyperdusk_dump_session", ...)` 返回）。
     * 所有 MAC 地址均严格脱敏为前 3 段 OUI（`XX:XX:XX:**:**:**`）。
     */
    fun buildDiagnosticBundle(): Bundle {
        val root = JSONObject()
        root.put("timestamp", System.currentTimeMillis())
        root.put("catalogModelsCount", OppoDeviceCatalog.allModels().size)
        root.put("registeredCallbackCount", miuiCallbacks.size)

        val sessionsArr = JSONArray()
        for ((addr, conn) in connections) {
            val s = conn.state
            sessionsArr.put(JSONObject().apply {
                put("maskedAddress", maskMac(addr))
                put("connected", conn.running.get() && conn.socket?.isConnected == true)
                put("uuid", conn.connectedUuid?.toString().orEmpty())
                put("modelName", conn.model.name)
                put("productId", conn.model.productId)
                put("virtualDeviceId", conn.model.virtualDeviceId)
                put("isGenericFallback", conn.model.isGenericFallback)
                put("firmwareVersion", s.firmwareVersion)
                put("colorId", s.colorId)
                put("leftBattery", s.leftBattery.level)
                put("leftCharging", s.leftBattery.charging)
                put("rightBattery", s.rightBattery.level)
                put("rightCharging", s.rightBattery.charging)
                put("boxBattery", s.boxBattery.level)
                put("boxCharging", s.boxBattery.charging)
                put("leftInEar", s.leftInEar)
                put("rightInEar", s.rightInEar)
                put("miuiAncMode", s.miuiAncMode)
                put("miuiAncLevelHex", s.miuiAncLevelHex)
                put("dualConnectEnabled", s.dualConnectEnabled)
                put("gameModeEnabled", s.gameModeEnabled)
                put("wearDetectEnabled", s.wearDetectEnabled)
                put("eqModeIndex", s.eqModeIndex)
                put("lastConnectError", conn.lastConnectError)
                put("lastUpdatedMs", s.lastUpdatedMs)
            })
        }
        root.put("activeSessions", sessionsArr)

        val logsArr = JSONArray()
        synchronized(packetLogRing) {
            for (line in packetLogRing) logsArr.put(line)
        }
        root.put("packetLogs", logsArr)

        return Bundle().apply {
            putBoolean("ok", true)
            putString("snapshot_json", root.toString())
        }
    }

    fun maskMac(mac: String?): String {
        if (mac.isNullOrBlank()) return "UNKNOWN"
        val parts = mac.trim().uppercase(Locale.ROOT).split(":")
        return if (parts.size == 6) {
            "${parts[0]}:${parts[1]}:${parts[2]}:**:**:**"
        } else {
            mac.take(8) + ":****"
        }
    }

    private fun appendLog(dir: String, mac: String, msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date())
        val line = "$ts [$dir] [${maskMac(mac)}] $msg"
        synchronized(packetLogRing) {
            if (packetLogRing.size >= MAX_LOG_ENTRIES) {
                packetLogRing.removeFirst()
            }
            packetLogRing.addLast(line)
        }
    }

    private fun closeQuietly(c: Closeable?) {
        runCatching { c?.close() }
    }
}
