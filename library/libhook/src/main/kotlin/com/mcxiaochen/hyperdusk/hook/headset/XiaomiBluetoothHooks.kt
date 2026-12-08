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
package com.mcxiaochen.hyperdusk.hook.headset

import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import com.mcxiaochen.hyperdusk.hook.headset.oppo.HeyMelodyPacketCodec
import com.mcxiaochen.hyperdusk.hook.headset.oppo.HeyMelodyRfcommSession
import com.mcxiaochen.hyperdusk.hook.headset.oppo.OppoArtworkRepository
import com.mcxiaochen.hyperdusk.hook.headset.oppo.OppoDeviceCatalog
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `com.xiaomi.bluetooth` 作用域 Hook：
 *
 * 1. 在 `BluetoothHeadsetService` 进程内托管唯一 `HeyMelodyRfcommSession` 蓝牙 RFCOMM 会话；
 * 2. 桥接 `BluetoothHeadsetService$HeadsetBinder`（`IMiuiHeadsetService`）至欢律协议栈，驱动原生设置页与三方查询；
 * 3. 拦截 `HeadsetProvider.openFile` 按需供给官方透明 PNG 贴图（含离线高清矢量兜底）；
 * 4. 桥接 `MiuiBluetoothNotification` 实现超级岛 / 焦点通知耳机图标与快连弹窗；
 * 5. 在 `MiuiBluetoothContentProvider.call` 暴露内部跨进程控制端点与脱敏诊断快照接口。
 */
internal object XiaomiBluetoothHooks {

    const val METHOD_HYPERDUSK_OPPO_CTRL = "hyperdusk_oppo_ctrl"

    private const val CLASS_MIUI_APPLICATION =
        "com.android.bluetooth.ble.MiuiApplication"
    private const val CLASS_HEADSET_SERVICE =
        "com.android.bluetooth.ble.app.headset.BluetoothHeadsetService"
    private const val CLASS_HEADSET_BINDER =
        "com.android.bluetooth.ble.app.headset.BluetoothHeadsetService\$HeadsetBinder"
    private const val CLASS_HEADSET_PROVIDER =
        "com.android.bluetooth.ble.app.headset.HeadsetProvider"
    private const val CLASS_DATA_PROVIDER =
        "com.android.bluetooth.ble.app.headset.miuibluetoothprovider.MiuiBluetoothContentProvider"
    private const val CLASS_NOTIFICATION =
        "com.android.bluetooth.ble.app.MiuiBluetoothNotification"

    private val VIRTUAL_ID_REGEX = Regex("(9900[0-9A-Za-z]{4,12})")
    private val SLOT_PNG_REGEX = Regex("png([0-4])", RegexOption.IGNORE_CASE)
    private val SLOT_PATH_REGEX = Regex("/([0-4])(?:/|\\.|_|$)")

    private val TRUSTED_CALLERS = setOf(
        HyperDuskKeys.PKG_SETTINGS,
        HyperDuskKeys.PKG_MILINK_SERVICE,
        HyperDuskKeys.PKG_SYSTEMUI,
        HyperDuskKeys.PKG_XIAOMI_BLUETOOTH,
        HyperDuskKeys.MODULE_PACKAGE
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listenerRegistered = AtomicBoolean(false)

    @Volatile
    private var appClassLoaderRef: ClassLoader? = null

    @Volatile
    private var appContextRef: WeakReference<Context>? = null

    @Volatile
    private var serviceRef: WeakReference<Service>? = null

    @Volatile
    private var notificationRef: WeakReference<Any>? = null

    @Volatile
    private var receiverRegistered: BroadcastReceiver? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        appClassLoaderRef = classLoader
        registerSessionListenerOnce(module)
        hookMiuiApplicationLifecycle(module, classLoader)
        hookHeadsetServiceLifecycle(module, classLoader)
        hookHeadsetBinder(module, classLoader)
        hookHeadsetResourceProvider(module, classLoader)
        hookMiuiBluetoothContentProvider(module, classLoader)
        hookMiuiBluetoothNotification(module, classLoader)
    }

    private fun isOppoFeatureEnabled(): Boolean =
        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_OPPO_HEADSET, false)

    private fun registerSessionListenerOnce(module: XposedModule) {
        if (!listenerRegistered.compareAndSet(false, true)) return
        HeyMelodyRfcommSession.addListener(object : HeyMelodyRfcommSession.SessionEventListener {
            override fun onStateUpdated(
                device: BluetoothDevice,
                model: OppoDeviceCatalog.OppoDeviceModel,
                state: HeyMelodyPacketCodec.OppoHeadsetState,
                isFirstHandshakeComplete: Boolean
            ) {
                OppoArtworkRepository.updateActiveColor(model.productId, state.colorId)
                val ctx = serviceRef?.get()?.applicationContext ?: appContextRef?.get()
                if (ctx != null) {
                    OppoArtworkRepository.ensureOfficialArtworkAsync(ctx, model, state.colorId)
                }
                if (isFirstHandshakeComplete && isOppoFeatureEnabled()) {
                    dispatchConnectUiIfEnabled(module, device, model, state)
                }
            }

            override fun onDisconnected(device: BluetoothDevice) {
                // 会话断开时清理通知管理队列（若存在）
                val notif = resolveNotificationManager() ?: return
                mainHandler.post {
                    runCatching {
                        ScReflect.call(notif, listOf("removeConnectManager"), device)
                    }
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun dispatchConnectUiIfEnabled(
        module: XposedModule,
        device: BluetoothDevice,
        model: OppoDeviceCatalog.OppoDeviceModel,
        state: HeyMelodyPacketCodec.OppoHeadsetState
    ) {
        val popupEnabled = HyperDuskPrefs.isFeatureEnabled(
            HyperDuskKeys.FEATURE_OPPO_HEADSET_POPUP,
            false
        )
        val islandEnabled = HyperDuskPrefs.isFeatureEnabled(
            HyperDuskKeys.FEATURE_OPPO_HEADSET_ISLAND,
            false
        )
        if (!popupEnabled && !islandEnabled) return

        val notif = resolveNotificationManager() ?: return
        val left = if (state.leftBattery.isValid) state.leftBattery.toXiaomiEncodedInt() else 100
        val right = if (state.rightBattery.isValid) state.rightBattery.toXiaomiEncodedInt() else 100
        val box = if (state.boxBattery.isValid) state.boxBattery.toXiaomiEncodedInt() else 255
        val virtualId = model.virtualDeviceId
        val address = runCatching { device.address }.getOrNull().orEmpty()
        val displayName = runCatching { device.alias ?: device.name }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: model.name

        mainHandler.postDelayed({
            try {
                if (popupEnabled) {
                    // FLAG_CONNECTED = 1：触发快连弹窗（并在系统开启超级岛时联动焦点通知）
                    ScReflect.call(
                        notif,
                        listOf("addConnectManager"),
                        device,
                        1,
                        1
                    )
                    ScReflect.call(
                        notif,
                        listOf("showConnectedToast", "handleShowConnectedToast"),
                        1,
                        left,
                        right,
                        box,
                        device,
                        virtualId
                    )
                } else if (islandEnabled && address.isNotEmpty()) {
                    // 仅开启超级岛 / 焦点通知而不弹快连半屏弹窗
                    ScReflect.call(
                        notif,
                        listOf("showNotificationForOS3"),
                        address,
                        displayName
                    ) ?: ScReflect.call(
                        notif,
                        listOf("showConnectNotification"),
                        address,
                        displayName,
                        virtualId
                    )
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, HyperDuskKeys.TAG, "dispatch OPPO connect UI failed", t)
            }
        }, 350L)
    }

    // ==================== 1. Application / Service 生命周期与蓝牙连接监听 ====================

    private fun hookMiuiApplicationLifecycle(module: XposedModule, classLoader: ClassLoader) {
        val appClass = classLoader.findClassOrNull(CLASS_MIUI_APPLICATION) ?: return
        appClass.findMethodOrNull("onCreate")?.let { method ->
            module.hookMethod("xbt:MiuiApplication#onCreate", method) { chain ->
                val result = chain.proceed()
                val app = chain.thisObject as? Context ?: return@hookMethod result
                val appCtx = app.applicationContext ?: app
                ensureXbtBridgeInitialized(module, appCtx, classLoader)
                if (isOppoFeatureEnabled()) {
                    mainHandler.postDelayed({
                        if (isOppoFeatureEnabled()) {
                            scanAlreadyConnectedOppoDevices(appCtx)
                        }
                    }, 1200L)
                }
                result
            }
        }
    }

    private fun ensureXbtBridgeInitialized(
        module: XposedModule,
        context: Context,
        classLoader: ClassLoader
    ) {
        val appCtx = context.applicationContext ?: context
        appContextRef = WeakReference(appCtx)
        HeyMelodyRfcommSession.attachContext(appCtx)
        refreshStaticNotificationRef(classLoader)
        registerConnectionReceiver(module, appCtx)
        if (isOppoFeatureEnabled()) {
            scanAlreadyConnectedOppoDevices(appCtx)
        }
    }

    private fun refreshStaticNotificationRef(classLoader: ClassLoader): Any? {
        notificationRef?.get()?.let { return it }
        return runCatching {
            val serviceClass = classLoader.findClassOrNull(CLASS_HEADSET_SERVICE) ?: return null
            val field = serviceClass.getDeclaredField("mMiuiBluetoothNotification").apply {
                isAccessible = true
            }
            val obj = field.get(null)
            if (obj != null) {
                notificationRef = WeakReference(obj)
            }
            obj
        }.getOrNull()
    }

    private fun resolveNotificationManager(): Any? =
        notificationRef?.get() ?: appClassLoaderRef?.let { refreshStaticNotificationRef(it) }

    @SuppressLint("MissingPermission", "UnspecifiedRegisterReceiverFlag")
    private fun hookHeadsetServiceLifecycle(module: XposedModule, classLoader: ClassLoader) {
        val serviceClass = classLoader.findClassOrNull(CLASS_HEADSET_SERVICE) ?: return

        serviceClass.findMethodOrNull("onCreate")?.let { method ->
            module.hookMethod("xbt:BluetoothHeadsetService#onCreate", method) { chain ->
                val result = chain.proceed()
                val service = chain.thisObject as? Service ?: return@hookMethod result
                serviceRef = WeakReference(service)
                ensureXbtBridgeInitialized(module, service.applicationContext ?: service, classLoader)
                result
            }
        }

        serviceClass.findMethodOrNull("onDestroy")?.let { method ->
            module.hookMethod("xbt:BluetoothHeadsetService#onDestroy", method) { chain ->
                val service = chain.thisObject as? Service
                val receiverCtx = appContextRef?.get() ?: service?.applicationContext ?: service
                val receiver = receiverRegistered
                if (receiverCtx != null && receiver != null) {
                    runCatching { receiverCtx.unregisterReceiver(receiver) }
                    receiverRegistered = null
                }
                chain.proceed()
            }
        }
    }

    @SuppressLint("MissingPermission", "UnspecifiedRegisterReceiverFlag")
    private fun registerConnectionReceiver(module: XposedModule, appCtx: Context) {
        if (receiverRegistered != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null || !isOppoFeatureEnabled()) return
                val action = intent.action ?: return
                val device = getDeviceExtra(intent) ?: return
                if (OppoDeviceCatalog.resolveDevice(device) == null) return

                when (action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        mainHandler.postDelayed({
                            if (isOppoFeatureEnabled() && isDeviceConnected(device)) {
                                HeyMelodyRfcommSession.ensureConnected(appCtx, device)
                            }
                        }, 800L)
                    }

                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        if (state == BluetoothProfile.STATE_CONNECTED) {
                            HeyMelodyRfcommSession.ensureConnected(appCtx, device)
                        } else if (state == BluetoothProfile.STATE_DISCONNECTED && !isDeviceConnected(device)) {
                            HeyMelodyRfcommSession.disconnect(device)
                        }
                    }

                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        HeyMelodyRfcommSession.disconnect(device)
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
            receiverRegistered = receiver
        } catch (t: Throwable) {
            module.log(Log.WARN, HyperDuskKeys.TAG, "register OPPO BT receiver failed", t)
        }
    }

    @SuppressLint("MissingPermission")
    private fun scanAlreadyConnectedOppoDevices(context: Context) {
        runCatching {
            val bonded = BluetoothAdapter.getDefaultAdapter()?.bondedDevices ?: return
            for (device in bonded) {
                if (isDeviceConnected(device) && OppoDeviceCatalog.resolveDevice(device) != null) {
                    HeyMelodyRfcommSession.ensureConnected(context, device)
                }
            }
        }
    }

    private fun isDeviceConnected(device: BluetoothDevice): Boolean =
        runCatching {
            (ScReflect.call(device, listOf("isConnected")) as? Boolean) == true
        }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun getDeviceExtra(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    // ==================== 2. HeadsetBinder (IMiuiHeadsetService) 桥接 ====================

    @SuppressLint("MissingPermission")
    private fun hookHeadsetBinder(module: XposedModule, classLoader: ClassLoader) {
        val binderClass = classLoader.findClassOrNull(CLASS_HEADSET_BINDER) ?: return
        val callbackClass = classLoader.findClassOrNull("com.android.bluetooth.ble.app.IMiuiHeadsetCallback")

        // 信任系统设置（含 android.uid.system:1000）、融合设备中心、SystemUI 与 HyperDusk 诊断调用
        binderClass.findMethodOrNull("signVerify", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#signVerify", method) { chain ->
                val pkg = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && pkg != null &&
                    (pkg in TRUSTED_CALLERS || pkg.startsWith("android.uid.system"))
                ) {
                    return@hookMethod true
                }
                chain.proceed()
            }
        }

        // 核心入口：返回 "<virtualDeviceId>,<24位能力掩码>" 激活原生 MIUIX 耳机详情页
        binderClass.findMethodOrNull("checkSupport", arrayOf(BluetoothDevice::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#checkSupport", method) { chain ->
                val orig = chain.proceed() as? String
                if (!orig.isNullOrEmpty() || !isOppoFeatureEnabled()) {
                    return@hookMethod orig
                }
                val device = chain.args.getOrNull(0) as? BluetoothDevice ?: return@hookMethod orig
                val model = OppoDeviceCatalog.resolveDevice(device) ?: return@hookMethod orig
                HeyMelodyRfcommSession.ensureConnected(serviceRef?.get()?.applicationContext, device)
                "${model.virtualDeviceId},${buildMiui24CapabilityBits(model)}"
            }
        }

        // 资源版本标识：当后台下载完官方高清透明 PNG 后版本号自动切换，触发设置页热更新替换兜底图
        binderClass.findMethodOrNull("getDeviceInfo", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#getDeviceInfo", method) { chain ->
                val deviceId = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.isOppoVirtualDeviceId(deviceId)) {
                    return@hookMethod resolveArtworkVersionInfo(deviceId!!)
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull("connect", arrayOf(BluetoothDevice::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#connect", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    HeyMelodyRfcommSession.ensureConnected(serviceRef?.get()?.applicationContext, device)
                    return@hookMethod null
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull("disconnect", arrayOf(BluetoothDevice::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#disconnect", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    // 设置页退出时不主动断开底层 RFCOMM 会话，仅在 ACL/A2DP 断开时释放，保持控制中心秒控
                    return@hookMethod null
                }
                chain.proceed()
            }
        }

        if (callbackClass != null) {
            binderClass.findMethodOrNull("register", arrayOf(callbackClass))?.let { method ->
                module.hookMethod("xbt:HeadsetBinder#register", method) { chain ->
                    if (isOppoFeatureEnabled()) {
                        HeyMelodyRfcommSession.registerMiuiCallback(chain.args.getOrNull(0), null)
                    }
                    chain.proceed()
                }
            }

            binderClass.findMethodOrNull(
                "registerCallbackDevice",
                arrayOf(callbackClass, BluetoothDevice::class.java)
            )?.let { method ->
                module.hookMethod("xbt:HeadsetBinder#registerCallbackDevice", method) { chain ->
                    val cb = chain.args.getOrNull(0)
                    val device = chain.args.getOrNull(1) as? BluetoothDevice
                    if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                        HeyMelodyRfcommSession.ensureConnected(serviceRef?.get()?.applicationContext, device)
                        HeyMelodyRfcommSession.registerMiuiCallback(cb, device)
                        return@hookMethod null
                    }
                    chain.proceed()
                }
            }

            binderClass.findMethodOrNull(
                "unregister",
                arrayOf(callbackClass, BluetoothDevice::class.java)
            )?.let { method ->
                module.hookMethod("xbt:HeadsetBinder#unregister", method) { chain ->
                    val cb = chain.args.getOrNull(0)
                    val device = chain.args.getOrNull(1) as? BluetoothDevice
                    HeyMelodyRfcommSession.unregisterMiuiCallback(cb)
                    if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                        return@hookMethod null
                    }
                    chain.proceed()
                }
            }
        }

        binderClass.findMethodOrNull("getDeviceConfig", arrayOf(BluetoothDevice::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#getDeviceConfig", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    HeyMelodyRfcommSession.refreshDeviceStatus(device)
                    return@hookMethod null
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull(
            "getCommonConfig",
            arrayOf(BluetoothDevice::class.java, String::class.java)
        )?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#getCommonConfig", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    HeyMelodyRfcommSession.refreshDeviceStatus(device)
                    return@hookMethod null
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull(
            "changeAncMode",
            arrayOf(Int::class.javaPrimitiveType!!, BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#changeAncMode", method) { chain ->
                val mode = chain.args.getOrNull(0) as? Int ?: 2
                val device = chain.args.getOrNull(1) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    HeyMelodyRfcommSession.setAncMode(device, mode)
                    return@hookMethod null
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull(
            "changeAncLevel",
            arrayOf(String::class.java, BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#changeAncLevel", method) { chain ->
                val levelHex = chain.args.getOrNull(0) as? String ?: "0000"
                val device = chain.args.getOrNull(1) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    HeyMelodyRfcommSession.setAncLevel(device, levelHex)
                    return@hookMethod null
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull(
            "setFunKey",
            arrayOf(
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                BluetoothDevice::class.java
            )
        )?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#setFunKey", method) { chain ->
                val keyHexInt = chain.args.getOrNull(1) as? Int ?: 0
                val device = chain.args.getOrNull(2) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    HeyMelodyRfcommSession.setXiaomiFunKey(device, keyHexInt)
                    return@hookMethod null
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull(
            "setCommonCommand",
            arrayOf(
                Int::class.javaPrimitiveType!!,
                String::class.java,
                BluetoothDevice::class.java
            )
        )?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#setCommonCommand", method) { chain ->
                val cmdId = chain.args.getOrNull(0) as? Int ?: -1
                val param = (chain.args.getOrNull(1) as? String).orEmpty()
                val device = chain.args.getOrNull(2) as? BluetoothDevice
                val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                if (model != null && device != null) {
                    return@hookMethod handleOppoCommonCommand(cmdId, param, device, model)
                }
                chain.proceed()
            }
        }

        // 融合设备中心（MiLink ThirdPartyHeadsetStrategy）联动接口
        binderClass.findMethodOrNull("checkIsThirdPartyHeadset", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#checkIsThirdPartyHeadset", method) { chain ->
                val addr = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && HeyMelodyRfcommSession.getModelByAddress(addr) != null) {
                    return@hookMethod true
                }
                chain.proceed()
            }
        }

        binderClass.findMethodOrNull("getThirdPartyBatteryState", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#getThirdPartyBatteryState", method) { chain ->
                val addr = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && HeyMelodyRfcommSession.getModelByAddress(addr) != null) {
                    val state = HeyMelodyRfcommSession.getState(addr)
                        ?: ensureSessionAndGetState(addr)
                    return@hookMethod (state ?: HeyMelodyPacketCodec.OppoHeadsetState())
                        .toXiaomiThirdPartyBatteryArray()
                }
                chain.proceed()
            }
        }

        listOf("getRingFindState", "getRingFindStateForThirdParty").forEach { methodName ->
            binderClass.findMethodOrNull(methodName, arrayOf(String::class.java))?.let { method ->
                module.hookMethod("xbt:HeadsetBinder#$methodName", method) { chain ->
                    val addr = chain.args.getOrNull(0) as? String
                    if (isOppoFeatureEnabled() && HeyMelodyRfcommSession.getModelByAddress(addr) != null) {
                        return@hookMethod HeyMelodyRfcommSession.getState(addr)?.findRinging == true
                    }
                    chain.proceed()
                }
            }
        }

        binderClass.findMethodOrNull(
            "ringFindForThirdPartyHeadset",
            arrayOf(String::class.java, Boolean::class.javaPrimitiveType!!)
        )?.let { method ->
            module.hookMethod("xbt:HeadsetBinder#ringFindForThirdPartyHeadset", method) { chain ->
                val addr = chain.args.getOrNull(0) as? String
                val play = chain.args.getOrNull(1) as? Boolean ?: false
                if (isOppoFeatureEnabled() && HeyMelodyRfcommSession.getModelByAddress(addr) != null) {
                    ensureSessionAndGetState(addr)
                    return@hookMethod HeyMelodyRfcommSession.setFindEarbuds(addr, play)
                }
                chain.proceed()
            }
        }
    }

    /**
     * 构造 `MiuiHeadsetFragment.loadDevice()` 解析的严格 24 位能力位图字符串：
     * - `[0]` OTA 固件刷写：固定 `'0'`（禁用小米固件升级）
     * - `[2]` 佩戴检测（`Ineartest`）
     * - `[3]` 音效 / 游戏低延迟模式（`AudioMode`）
     * - `[6]` 双设备连接（`MultiConnectMode`）
     * - `[16]` 降噪 / 通透模式卡片（`groupAncCard`）
     */
    private fun buildMiui24CapabilityBits(model: OppoDeviceCatalog.OppoDeviceModel): String {
        val bits = CharArray(24) { '0' }
        if (model.supportsWearDetect) bits[2] = '1'
        if (model.supportsGameMode || model.supportsEq) bits[3] = '1'
        if (model.supportsDualConnect) bits[6] = '1'
        if (model.supportsAnc) bits[16] = '1'
        return String(bits)
    }

    private fun resolveArtworkVersionInfo(virtualDeviceId: String): String =
        OppoArtworkRepository.getArtworkVersionTag(
            serviceRef?.get()?.applicationContext,
            virtualDeviceId
        )

    @SuppressLint("MissingPermission")
    private fun handleOppoCommonCommand(
        cmdId: Int,
        param: String,
        device: BluetoothDevice,
        model: OppoDeviceCatalog.OppoDeviceModel
    ): String {
        HeyMelodyRfcommSession.ensureConnected(serviceRef?.get()?.applicationContext, device)
        val state = HeyMelodyRfcommSession.getState(device.address)
            ?: HeyMelodyPacketCodec.OppoHeadsetState(productId = model.productId)

        return when (cmdId) {
            // 禁用 Qigsaw 独立插件页跳转，强制进入原生 MIUIX MiuiHeadsetFragment
            120 -> "false"
            133 -> ""
            // 静默升级开关：固定关闭
            117 -> "false"
            // 佩戴状态查询（"1" 表示已佩戴，允许无需入耳校验即可切换降噪）
            102 -> state.toXiaomiWearStatusString()
            // 按键能力掩码（开放左右耳长按/双击/三击配置）
            106 -> "000011101110"
            // FIRST_INFOS 首屏缓存串
            109 -> state.toXiaomiFirstInfos()
            // 主动刷新状态
            107, 122 -> {
                HeyMelodyRfcommSession.refreshDeviceStatus(device)
                state.toXiaomiRefreshCsv()
            }
            // AudioMode：01=游戏低延迟开启，00/02=关闭游戏低延迟（或切换默认/人声 EQ）
            1 -> {
                val enableGame = param == "01" || param == "1"
                if (model.supportsGameMode) {
                    HeyMelodyRfcommSession.setFeatureSwitch(
                        device,
                        HeyMelodyPacketCodec.FEATURE_ID_GAME_MODE,
                        enableGame
                    )
                } else if (model.supportsEq) {
                    val eqIdx = when (param) {
                        "02", "2" -> 2
                        "01", "1" -> 3
                        else -> 1
                    }
                    HeyMelodyRfcommSession.setEqualizerMode(device, eqIdx)
                }
                "true"
            }
            // MultiConnectMode：双设备连接（01 开启 / 00 关闭）
            4 -> {
                val enableDual = param == "01" || param == "1" || param.equals("true", ignoreCase = true)
                HeyMelodyRfcommSession.setFeatureSwitch(
                    device,
                    HeyMelodyPacketCodec.FEATURE_ID_DUAL_CONNECT,
                    enableDual
                )
                "true"
            }
            // 高清音质开关
            121 -> {
                val enableHd = param.endsWith("1") || param.equals("true", ignoreCase = true)
                HeyMelodyRfcommSession.setFeatureSwitch(
                    device,
                    HeyMelodyPacketCodec.FEATURE_ID_HIGH_QUALITY_AUDIO,
                    enableHd
                )
                "true"
            }
            else -> ""
        }
    }

    private fun ensureSessionAndGetState(address: String?): HeyMelodyPacketCodec.OppoHeadsetState? {
        if (address.isNullOrBlank()) return null
        val device = runCatching {
            BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(address.uppercase(Locale.ROOT))
        }.getOrNull() ?: return null
        HeyMelodyRfcommSession.ensureConnected(serviceRef?.get()?.applicationContext, device)
        return HeyMelodyRfcommSession.getState(address)
    }

    // ==================== 3. HeadsetProvider 高清透明贴图流供给 ====================

    private fun hookHeadsetResourceProvider(module: XposedModule, classLoader: ClassLoader) {
        val providerClass = classLoader.findClassOrNull(CLASS_HEADSET_PROVIDER) ?: return
        val openFileMethod = providerClass.findMethodOrNull(
            "openFile",
            arrayOf(Uri::class.java, String::class.java)
        ) ?: return

        module.hookMethod("xbt:HeadsetProvider#openFile", openFileMethod) { chain ->
            val uri = chain.args.getOrNull(0) as? Uri
            val uriStr = uri?.toString().orEmpty()
            if (isOppoFeatureEnabled() && uriStr.contains(HyperDuskKeys.OPPO_VIRTUAL_DEVICE_ID_PREFIX)) {
                val provider = chain.thisObject as? ContentProvider
                val ctx = provider?.context ?: serviceRef?.get()?.applicationContext
                val virtualId = VIRTUAL_ID_REGEX.find(uriStr)?.groupValues?.getOrNull(1)
                if (ctx != null && !virtualId.isNullOrEmpty()) {
                    val slot = parseArtworkSlot(uriStr)
                    val file = OppoArtworkRepository.getArtworkFile(ctx, virtualId, slot)
                    if (file != null && file.isFile) {
                        return@hookMethod ParcelFileDescriptor.open(
                            file,
                            ParcelFileDescriptor.MODE_READ_ONLY
                        )
                    }
                }
            }
            chain.proceed()
        }
    }

    private fun parseArtworkSlot(uriStr: String): Int {
        SLOT_PNG_REGEX.find(uriStr)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        SLOT_PATH_REGEX.find(uriStr)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        val lower = uriStr.lowercase(Locale.ROOT)
        return when {
            lower.contains("left") -> OppoArtworkRepository.SLOT_LEFT
            lower.contains("right") -> OppoArtworkRepository.SLOT_RIGHT
            lower.contains("box") || lower.contains("case") -> OppoArtworkRepository.SLOT_BOX
            else -> OppoArtworkRepository.SLOT_HERO
        }
    }

    // ==================== 4. MiuiBluetoothContentProvider 跨进程控制与诊断快照 ====================

    private fun hookMiuiBluetoothContentProvider(module: XposedModule, classLoader: ClassLoader) {
        val providerClass = classLoader.findClassOrNull(CLASS_DATA_PROVIDER) ?: return
        val callMethod = providerClass.findMethodOrNull(
            "call",
            arrayOf(String::class.java, String::class.java, Bundle::class.java)
        ) ?: return

        module.hookMethod("xbt:MiuiBluetoothContentProvider#call", callMethod) { chain ->
            val method = chain.args.getOrNull(0) as? String
            val arg = chain.args.getOrNull(1) as? String
            val extras = chain.args.getOrNull(2) as? Bundle
            val provider = chain.thisObject as? ContentProvider
            val callingPkg = runCatching { provider?.callingPackage }.getOrNull().orEmpty()

            // 1. HyperDusk App 一键诊断快照导出（即使总开关尚未打开，也允许模块本体读取状态排障）
            if (method == HyperDuskKeys.METHOD_HYPERDUSK_DUMP_SESSION &&
                callingPkg == HyperDuskKeys.MODULE_PACKAGE
            ) {
                HeyMelodyRfcommSession.attachContext(provider?.context)
                return@hookMethod HeyMelodyRfcommSession.buildDiagnosticBundle().apply {
                    putBoolean("featureEnabled", isOppoFeatureEnabled())
                    putInt("catalogModelCount", OppoDeviceCatalog.allModels().size)
                }
            }

            // 2. 系统设置与融合设备中心跨进程读写控制桥（零重复 RFCOMM 连接）
            if (method == METHOD_HYPERDUSK_OPPO_CTRL &&
                isOppoFeatureEnabled() &&
                callingPkg in TRUSTED_CALLERS
            ) {
                HeyMelodyRfcommSession.attachContext(provider?.context)
                return@hookMethod handleCrossProcessOppoControl(provider?.context, arg, extras)
            }

            chain.proceed()
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleCrossProcessOppoControl(
        context: Context?,
        addressArg: String?,
        extras: Bundle?
    ): Bundle {
        val reply = Bundle()
        val action = extras?.getString("action").orEmpty()
        val deviceFromBundle = extras?.let { b ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                b.getParcelable("device", BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                b.getParcelable("device")
            }
        }
        val device = deviceFromBundle ?: addressArg?.takeIf { it.isNotBlank() }?.let { addr ->
            runCatching {
                BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(addr.uppercase(Locale.ROOT))
            }.getOrNull()
        }

        val model = OppoDeviceCatalog.resolveDevice(device)
        if (device == null || model == null) {
            reply.putBoolean("supported", false)
            return reply
        }

        val addr = runCatching { device.address.uppercase(Locale.ROOT) }.getOrDefault("")
        if (isDeviceConnected(device)) {
            HeyMelodyRfcommSession.ensureConnected(context ?: serviceRef?.get()?.applicationContext, device)
        }

        when (action) {
            "set_anc_mode" -> {
                val miuiAncMode = extras?.getInt("mode", HeyMelodyPacketCodec.MIUI_ANC_OFF)
                    ?: HeyMelodyPacketCodec.MIUI_ANC_OFF
                val ok = HeyMelodyRfcommSession.setAncMode(device, miuiAncMode)
                reply.putBoolean("ok", ok)
            }

            "set_feature" -> {
                val featureId = extras?.getInt("featureId", 0) ?: 0
                val enabled = extras?.getBoolean("enabled", false) ?: false
                val ok = HeyMelodyRfcommSession.setFeatureSwitch(device, featureId, enabled)
                reply.putBoolean("ok", ok)
            }

            "set_eq" -> {
                val eqMode = extras?.getInt("eqMode", 1) ?: 1
                val ok = HeyMelodyRfcommSession.setEqualizerMode(device, eqMode)
                reply.putBoolean("ok", ok)
            }

            "set_find_ring" -> {
                val play = extras?.getBoolean("play", false) ?: false
                val ok = HeyMelodyRfcommSession.setFindEarbuds(addr, play)
                reply.putBoolean("ok", ok)
            }

            "refresh" -> {
                HeyMelodyRfcommSession.refreshDeviceStatus(device)
                reply.putBoolean("ok", true)
            }
        }

        val state = HeyMelodyRfcommSession.getState(addr)
            ?: HeyMelodyPacketCodec.OppoHeadsetState(productId = model.productId)

        reply.putBoolean("supported", true)
        reply.putBoolean("sessionConnected", HeyMelodyRfcommSession.isConnectedSession(addr))
        reply.putString("virtualDeviceId", model.virtualDeviceId)
        reply.putString("productId", model.productId)
        reply.putString("modelName", model.name)
        reply.putBoolean("ancSupported", model.supportsAnc)
        reply.putBoolean("eqSupported", model.supportsEq)
        reply.putIntArray("eqModes", model.eqModes.toIntArray())
        reply.putBoolean("gameModeSupported", model.supportsGameMode)
        reply.putBoolean("dualConnectSupported", model.supportsDualConnect)
        reply.putBoolean("wearDetectSupported", model.supportsWearDetect)
        reply.putBoolean("hiResSupported", model.supportsHiRes)
        reply.putBoolean("findSupported", model.supportsFindDevice)

        reply.putInt("leftBat", if (state.leftBattery.isValid) state.leftBattery.level else -1)
        reply.putInt("rightBat", if (state.rightBattery.isValid) state.rightBattery.level else -1)
        reply.putInt("boxBat", if (state.boxBattery.isValid) state.boxBattery.level else -1)
        reply.putBoolean("leftChg", state.leftBattery.charging)
        reply.putBoolean("rightChg", state.rightBattery.charging)
        reply.putBoolean("boxChg", state.boxBattery.charging)
        reply.putInt("miuiAncMode", state.miuiAncMode)
        reply.putInt("oppoAncTop", HeyMelodyPacketCodec.miuiAncModeToOppoTopIndex(state.miuiAncMode))
        reply.putInt("oppoAncSub", state.oppoAncSubIndex)
        reply.putBoolean("wearDetect", state.wearDetectEnabled)
        reply.putBoolean("gameMode", state.gameModeEnabled)
        reply.putBoolean("dualConnect", state.dualConnectEnabled)
        reply.putBoolean("hiRes", state.hiResEnabled)
        reply.putInt("eqMode", state.eqModeIndex)
        reply.putBoolean("findRinging", state.findRinging)
        reply.putString("firmware", state.firmwareVersion)
        return reply
    }

    // ==================== 5. MiuiBluetoothNotification 超级岛与焦点通知贴图 ====================

    private fun hookMiuiBluetoothNotification(module: XposedModule, classLoader: ClassLoader) {
        val notifClass = classLoader.findClassOrNull(CLASS_NOTIFICATION) ?: return

        // 捕获实时通知管理器实例，供握手完成后触发快连弹窗 / 焦点通知
        for (ctor in notifClass.declaredConstructors) {
            try {
                module.hook(ctor)
                    .setId("xbt:MiuiBluetoothNotification#<init>")
                    .intercept { chain ->
                        val res = chain.proceed()
                        chain.thisObject?.let { notificationRef = WeakReference(it) }
                        res
                    }
            } catch (_: Throwable) {
            }
        }

        // 注入超级岛 / 焦点通知（miui.focus.pic_earphone）透明高清耳机贴图 Icon
        notifClass.findMethodOrNull("getHeadsetPic", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("xbt:MiuiBluetoothNotification#getHeadsetPic", method) { chain ->
                val deviceId = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.isOppoVirtualDeviceId(deviceId)) {
                    val notifObj = chain.thisObject
                    val ctx = (ScReflect.fieldValue(notifObj, "mContext") as? Context)
                        ?: serviceRef?.get()?.applicationContext
                    if (ctx != null) {
                        OppoArtworkRepository.getFocusNotificationIcon(ctx, deviceId!!)?.let {
                            return@hookMethod it
                        }
                    }
                }
                chain.proceed()
            }
        }

        // 允许 OPPO 虚拟型号进入超级岛 / 焦点通知展示分支
        listOf(
            "isSupportShowNotificationHandle",
            "isSupportShowNotificationForSpecialHeadsets"
        ).forEach { methodName ->
            notifClass.findMethodOrNull(
                methodName,
                arrayOf(String::class.java, Context::class.java)
            )?.let { method ->
                module.hookMethod("xbt:MiuiBluetoothNotification#$methodName", method) { chain ->
                    val deviceId = chain.args.getOrNull(0) as? String
                    if (isOppoFeatureEnabled() &&
                        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_OPPO_HEADSET_ISLAND, false) &&
                        OppoDeviceCatalog.isOppoVirtualDeviceId(deviceId)
                    ) {
                        return@hookMethod true
                    }
                    chain.proceed()
                }
            }
        }
    }
}
