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

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * 欢律（HeyMelody `OPOv1Wrapper`）底层二进制帧编解码器与小米 `IMiuiHeadsetService` 协议桥接转换器。
 *
 * 链路层帧结构（`LN8/c` + `LM8/b`）：
 * - `byte[0]`      : `0xAA` 魔数
 * - `byte[1..k]`   : 7-bit LEB128 剩余长度（`controlFSN` 1 字节 + `reserved` 1 字节 + 内部 Packet 字节数）
 * - `byte[k+1]`    : `controlFSN`（单包不分片为 `0x00`）
 * - `byte[k+2]`    : 协议保留/子通道字节（现代机型固定 `0x00`）
 * - `byte[k+3..]`  : 内部 5 字节头 Packet（`cmd: uint16LE`, `seq: uint8`, `len: uint16LE`, `payload: byte[len]`）
 */
object HeyMelodyPacketCodec {

    const val FRAME_MAGIC: Byte = 0xAA.toByte()

    // 查询指令 (0x01xx -> 响应 0x81xx)
    const val CMD_GET_PROTOCOL_VERSION = 0x0100
    const val CMD_GET_CAPABILITY = 0x0101
    const val CMD_GET_VID = 0x0102
    const val CMD_GET_PID = 0x0103
    const val CMD_GET_FIRMWARE_VERSION = 0x0105
    const val CMD_GET_BATTERY = 0x0106
    const val CMD_GET_MTU = 0x0107
    const val CMD_GET_KEY_FUNCTIONS = 0x0108
    const val CMD_GET_NOISE_REDUCTION = 0x010C
    const val CMD_GET_FEATURE_SWITCH = 0x010D
    const val CMD_GET_EQUALIZER_MODE = 0x0115
    const val CMD_GET_COLOR_ID = 0x011D
    const val CMD_GET_EARPHONE_IDENTITY = 0x011E

    // 异步通知注册与推送 (0x02xx)
    const val CMD_REGISTER_NOTIFICATION = 0x0200
    const val CMD_NOTIFY_EAR_STATUS = 0x0202
    const val CMD_NOTIFY_BATTERY = 0x0203
    const val CMD_NOTIFY_NOISE_REDUCTION = 0x0204
    const val CMD_NOTIFY_FEATURE_SWITCH = 0x0205
    const val CMD_NOTIFY_PUBLIC_EVENT = 0x0206

    // 控制设置指令 (0x04xx -> 响应 0x84xx)
    const val CMD_SET_FIND_DEVICE = 0x0400
    const val CMD_SET_FIND_DEVICE_ALT = 0x0401
    const val CMD_SET_KEY_FUNCTIONS = 0x0402
    const val CMD_SET_FEATURE_SWITCH = 0x0403
    const val CMD_SET_NOISE_REDUCTION = 0x0404
    const val CMD_SET_EQUALIZER_MODE = 0x0406
    const val CMD_SET_FIND_PER_EAR = 0x040D

    // 特性开关 FeatureType ID (对应 PollCommandManager 0x010D / SetCommandManager 0x0403)
    const val FEATURE_ID_WEAR_DETECTION = 4
    const val FEATURE_ID_FIND_BASE = 5
    const val FEATURE_ID_GAME_MODE = 6
    const val FEATURE_ID_PERSONAL_NOISE = 12
    const val FEATURE_ID_DUAL_CONNECT = 17
    const val FEATURE_ID_HIGH_QUALITY_AUDIO = 24

    // 设备部位类型
    const val DEV_LEFT = 1
    const val DEV_RIGHT = 2
    const val DEV_BOX = 3

    // 小米降噪模式常量 (MiuiHeadsetFragment / MiLink AncBatteryController)
    // 0 = 关闭, 1 = 降噪开启, 2 = 通透模式
    const val MIUI_ANC_OFF = 0
    const val MIUI_ANC_ON = 1
    const val MIUI_ANC_TRANSPARENT = 2

    data class Packet(
        val command: Int,
        val sequence: Int,
        val payload: ByteArray
    ) {
        val isResponse: Boolean get() = (command and 0x8000) != 0
        val baseCommand: Int get() = command and 0x7FFF

        fun toInnerBytes(): ByteArray {
            val out = ByteArray(5 + payload.size)
            writeUInt16LE(command, out, 0)
            out[2] = (sequence and 0xFF).toByte()
            writeUInt16LE(payload.size, out, 3)
            if (payload.isNotEmpty()) {
                System.arraycopy(payload, 0, out, 5, payload.size)
            }
            return out
        }
    }

    /** 将内部 Packet 封装为单包 `0xAA` 链路帧（默认使用欢律 7 字节完整帧头）。 */
    fun encodeFrame(packet: Packet, legacySixByteHeader: Boolean = false): ByteArray {
        val inner = packet.toInnerBytes()
        val reservedBytes = if (legacySixByteHeader) 0 else 1
        val bodyLen = 1 + reservedBytes + inner.size
        val out = ByteArrayOutputStream(bodyLen + 4)
        out.write(0xAA)
        var rem = bodyLen
        while (rem > 0x7F) {
            out.write((rem and 0x7F) or 0x80)
            rem = rem ushr 7
        }
        out.write(rem and 0x7F)
        out.write(0x00) // controlFSN: 单帧不分片
        if (!legacySixByteHeader) {
            out.write(0x00) // LN8/c 校验偏移字节 (from = v1 + 3)
        }
        out.write(inner)
        return out.toByteArray()
    }

    /**
     * 流式粘包/分片重组器。从 RFCOMM InputStream 读入任意字节块后投喂给 `feed`，输出完整解包后的 `Packet` 列表。
     */
    class FrameStreamDecoder {
        private var buffer = ByteArray(0)
        private val sliceAssembly = ByteArrayOutputStream()

        @Synchronized
        fun reset() {
            buffer = ByteArray(0)
            sliceAssembly.reset()
        }

        @Synchronized
        fun feed(chunk: ByteArray, length: Int = chunk.size): List<Packet> {
            if (length <= 0) return emptyList()
            val merged = ByteArray(buffer.size + length)
            System.arraycopy(buffer, 0, merged, 0, buffer.size)
            System.arraycopy(chunk, 0, merged, buffer.size, length)
            buffer = merged

            val out = mutableListOf<Packet>()
            var pos = 0
            while (pos < buffer.size) {
                // 寻找 0xAA 帧头
                if (buffer[pos] != FRAME_MAGIC) {
                    pos++
                    continue
                }
                if (pos + 2 >= buffer.size) break
                val b1 = buffer[pos + 1].toInt() and 0xFF
                val varintBytes: Int
                val frameBodyLen: Int
                if ((b1 and 0x80) == 0) {
                    varintBytes = 1
                    frameBodyLen = b1
                } else {
                    if (pos + 3 >= buffer.size) break
                    val b2 = buffer[pos + 2].toInt() and 0xFF
                    varintBytes = 2
                    frameBodyLen = (b1 and 0x7F) or ((b2 and 0x7F) shl 7)
                }
                if (frameBodyLen <= 1 || frameBodyLen > 4096) {
                    // 非法帧头，跳过当前 0xAA 继续同步
                    pos++
                    continue
                }
                val totalFrameLen = 1 + varintBytes + frameBodyLen
                if (pos + totalFrameLen > buffer.size) {
                    // 半包，等待后续字节
                    break
                }
                val fsnPos = pos + 1 + varintBytes
                val controlFsn = buffer[fsnPos].toInt() and 0xFF
                val dataStart = fsnPos + 1
                val dataLen = frameBodyLen - 1

                if ((controlFsn and 0xC0) == 0) {
                    // 单帧完整包
                    sliceAssembly.reset()
                    parseInnerPacket(buffer, dataStart, dataLen)?.let { out.add(it) }
                } else {
                    // 多分片包：bit7/bit6 标识起止分片
                    val sliceType = (controlFsn ushr 6) and 0x03
                    if (sliceType == 0x01) {
                        sliceAssembly.reset()
                    }
                    sliceAssembly.write(buffer, dataStart, dataLen)
                    if (sliceType == 0x03) {
                        val full = sliceAssembly.toByteArray()
                        sliceAssembly.reset()
                        parseInnerPacket(full, 0, full.size)?.let { out.add(it) }
                    }
                }
                pos += totalFrameLen
            }

            buffer = if (pos >= buffer.size) {
                ByteArray(0)
            } else if (pos > 0) {
                buffer.copyOfRange(pos, buffer.size)
            } else {
                buffer
            }
            return out
        }

        private fun parseInnerPacket(src: ByteArray, offset: Int, len: Int): Packet? {
            if (len < 5 || offset + len > src.size) return null
            // 现代欢律 7 字节帧头：controlFSN 后紧跟 reserved(0x00) 与 5 字节 Packet 头，payloadLen 精确匹配 len - 6
            if (len >= 6 && (src[offset].toInt() and 0xFF) == 0) {
                val payloadLen7 = readUInt16LE(src, offset + 4)
                if (payloadLen7 == len - 6) {
                    val cmd = readUInt16LE(src, offset + 1)
                    val seq = src[offset + 3].toInt() and 0xFF
                    val payload = src.copyOfRange(offset + 6, offset + 6 + payloadLen7)
                    return Packet(cmd, seq, payload)
                }
            }
            val cmd = readUInt16LE(src, offset)
            val seq = src[offset + 2].toInt() and 0xFF
            val payloadLen = readUInt16LE(src, offset + 3)
            val actualLen = payloadLen.coerceIn(0, len - 5)
            val payload = src.copyOfRange(offset + 5, offset + 5 + actualLen)
            return Packet(cmd, seq, payload)
        }
    }

    // ==================== 请求包构造器 ====================

    fun buildRegisterNotifications(seq: Int): Packet =
        Packet(CMD_REGISTER_NOTIFICATION, seq, ByteArray(0))

    fun buildQueryProtocolVersion(seq: Int): Packet =
        Packet(CMD_GET_PROTOCOL_VERSION, seq, ByteArray(0))

    fun buildQueryCapability(seq: Int): Packet =
        Packet(CMD_GET_CAPABILITY, seq, byteArrayOf(0x00, 0x02))

    fun buildQueryVid(seq: Int): Packet =
        Packet(CMD_GET_VID, seq, byteArrayOf(0x9A.toByte(), 0x07))

    fun buildQueryPid(seq: Int): Packet =
        Packet(CMD_GET_PID, seq, ByteArray(0))

    fun buildQueryFirmwareVersion(seq: Int): Packet =
        Packet(CMD_GET_FIRMWARE_VERSION, seq, ByteArray(0))

    fun buildQueryBattery(seq: Int): Packet =
        Packet(CMD_GET_BATTERY, seq, ByteArray(0))

    fun buildQueryColorId(seq: Int): Packet =
        Packet(CMD_GET_COLOR_ID, seq, ByteArray(0))

    fun buildQueryNoiseReduction(seq: Int): Packet =
        Packet(CMD_GET_NOISE_REDUCTION, seq, byteArrayOf(0x02, 0x01))

    fun buildQueryNoiseReductionDepth(seq: Int): Packet =
        Packet(CMD_GET_NOISE_REDUCTION, seq, byteArrayOf(0x04, 0x01))

    fun buildQueryEqualizer(seq: Int): Packet =
        Packet(CMD_GET_EQUALIZER_MODE, seq, ByteArray(0))

    fun buildQueryKeyFunctions(seq: Int): Packet =
        Packet(CMD_GET_KEY_FUNCTIONS, seq, byteArrayOf(0x01, 0x02, 0x03))

    fun buildQueryFeatureSwitches(seq: Int): Packet {
        val ids = byteArrayOf(
            FEATURE_ID_WEAR_DETECTION.toByte(),
            FEATURE_ID_FIND_BASE.toByte(),
            FEATURE_ID_GAME_MODE.toByte(),
            FEATURE_ID_PERSONAL_NOISE.toByte(),
            FEATURE_ID_DUAL_CONNECT.toByte(),
            FEATURE_ID_HIGH_QUALITY_AUDIO.toByte()
        )
        val payload = ByteArray(1 + ids.size)
        payload[0] = ids.size.toByte()
        System.arraycopy(ids, 0, payload, 1, ids.size)
        return Packet(CMD_GET_FEATURE_SWITCH, seq, payload)
    }

    /**
     * 切换顶层降噪模式：
     * - OPPO `protocolIndex`: `0` = 关闭, `1` = 降噪开启, `2` = 通透模式
     * - `CurrentNoiseModeInfo` bitmask 编码: `[0x01, (1 << protocolIndex), 0x01]`
     */
    fun buildSetAncTopMode(seq: Int, oppoProtocolIndex: Int): Packet {
        val bitmask = (1 shl oppoProtocolIndex.coerceIn(0, 7)).toByte()
        return Packet(CMD_SET_NOISE_REDUCTION, seq, byteArrayOf(0x01, bitmask, 0x01))
    }

    /**
     * 切换降噪深度子档位（例如 OPPO Enco Air4 Pro：`7`=智能动态, `4`=深度, `5`=中度, `6`=轻度）。
     */
    fun buildSetAncSubLevel(seq: Int, subProtocolIndex: Int): Packet =
        Packet(CMD_SET_NOISE_REDUCTION, seq, byteArrayOf(0x01, 0x04, (subProtocolIndex and 0xFF).toByte()))

    fun buildSetFeatureSwitch(seq: Int, featureId: Int, enabled: Boolean): Packet =
        Packet(
            CMD_SET_FEATURE_SWITCH,
            seq,
            byteArrayOf((featureId and 0xFF).toByte(), if (enabled) 0x01 else 0x00)
        )

    fun buildSetEqualizerMode(seq: Int, eqModeIndex: Int): Packet =
        Packet(CMD_SET_EQUALIZER_MODE, seq, byteArrayOf((eqModeIndex and 0xFF).toByte()))

    fun buildSetKeyFunction(seq: Int, earType: Int, button: Int, action: Int, function: Int): Packet =
        Packet(
            CMD_SET_KEY_FUNCTIONS,
            seq,
            byteArrayOf(
                0x01,
                (earType and 0xFF).toByte(),
                (button and 0xFF).toByte(),
                (action and 0xFF).toByte(),
                (function and 0xFF).toByte()
            )
        )

    fun buildSetFindDevice(seq: Int, play: Boolean): Packet =
        Packet(CMD_SET_FIND_DEVICE, seq, byteArrayOf(if (play) 0x01 else 0x00))

    // ==================== 耳机实时状态容器与解析 ====================

    data class EarBattery(
        val level: Int = -1,
        val charging: Boolean = false
    ) {
        val isValid: Boolean get() = level in 0..100

        /** 小米 `MiuiHeadsetBattery` 编码：最高位 0x80 表示充电，低 7 位表示 0..100 电量。 */
        fun toXiaomiEncodedInt(): Int {
            if (!isValid) return 255
            return (level.coerceIn(0, 100)) or (if (charging) 0x80 else 0x00)
        }
    }

    data class OppoHeadsetState(
        var productId: String = "",
        var colorId: Int = 0,
        var firmwareVersion: String = "1.0.0",
        var leftBattery: EarBattery = EarBattery(),
        var rightBattery: EarBattery = EarBattery(),
        var boxBattery: EarBattery = EarBattery(),
        var leftInEar: Boolean = true,
        var rightInEar: Boolean = true,
        var leftInBox: Boolean = false,
        var rightInBox: Boolean = false,
        var boxCoverOpen: Boolean = false,
        var miuiAncMode: Int = MIUI_ANC_OFF,
        /** 小米 4 位降噪等级编码：`0000`=关闭, `0200`=通透, `0103`=自适应/智能, `0102`=深度, `0100`=均衡/中度, `0101`=轻度 */
        var miuiAncLevelHex: String = "0000",
        var oppoAncSubIndex: Int = 7,
        var wearDetectEnabled: Boolean = true,
        var dualConnectEnabled: Boolean = false,
        var gameModeEnabled: Boolean = false,
        var hiResEnabled: Boolean = false,
        var eqModeIndex: Int = 0,
        var findRinging: Boolean = false,
        var lastUpdatedMs: Long = System.currentTimeMillis()
    ) {
        /**
         * 小米 `setCommonCommand(102, ...)` 佩戴状态返回值：
         * `"1"` = 双耳佩戴（允许切换全部降噪模式）；`"2"` / `"3"` = 单耳；`"0"` = 未佩戴。
         * 当耳机未上报入耳传感器或关闭佩戴检测时默认返回 `"1"`，避免误拦用户切降噪。
         */
        fun toXiaomiWearStatusString(): String {
            if (!wearDetectEnabled) return "1"
            return when {
                leftInEar && rightInEar -> "1"
                leftInEar -> "2"
                rightInEar -> "3"
                leftInBox && rightInBox -> "0"
                else -> "1"
            }
        }

        /**
         * 小米 `FIRST_INFOS<mac>` 的 4 段 `|` 分隔初始化串：
         * `ancMode|ancLevelMap|batteryCsv|windNoise`
         */
        fun toXiaomiFirstInfos(): String {
            val levelMap = "0000;0102;0200"
            val batPart = "${leftBattery.toXiaomiEncodedInt()},${rightBattery.toXiaomiEncodedInt()},${boxBattery.toXiaomiEncodedInt()}"
            return "$miuiAncMode|$levelMap|$batPart|00"
        }

        /**
         * 小米 `MiuiHeadsetFragment.refreshStatus(mac, csv)` 严格要求的 **16 字段逗号分隔** 状态串：
         * - `[0..2]` : 左耳、右耳、充电盒电量（`0x80` 充电标志 | `0..100`）
         * - `[3]`    : `fwVersionCode+fwVersionDisplay`（置较高数值避免触发小米固件 OTA 红点）
         * - `[4]`    : 4 位 VID（固定 `079A`）
         * - `[5]`    : 4 位 PID（取 `productId` 前 4 位）
         * - `[6]`    : 颜色 ID
         * - `[7]`    : 4 位降噪等级编码（如 `0102`, `0000`, `0200`）
         * - `[8]`    : 佩戴检测开关布尔值（`"true"` / `"false"`）
         * - `[9..10]`: 留空避免覆盖触控初始化
         * - `[11]`   : 音效/游戏模式状态（`refreshConfigInfo(1, ...)`）
         * - `[12]`   : 18 位触控按键映射或留空
         * - `[13]`   : 自动接听开关（`"00"`）
         * - `[14]`   : 双设备连接开关（`"01"` / `"00"`）
         * - `[15]`   : 尾部占位
         */
        fun toXiaomiRefreshCsv(): String {
            val cleanFw = firmwareVersion.replace(",", ".").replace("+", ".").ifBlank { "1.0.0" }
            val pid4 = productId.take(4).padStart(4, '0')
            val fields = arrayOf(
                leftBattery.toXiaomiEncodedInt().toString(),
                rightBattery.toXiaomiEncodedInt().toString(),
                boxBattery.toXiaomiEncodedInt().toString(),
                "9999+$cleanFw",
                "079A",
                pid4,
                colorId.toString(),
                miuiAncLevelHex,
                wearDetectEnabled.toString(),
                "",
                "",
                if (gameModeEnabled) "01" else "00",
                "",
                "00",
                if (dualConnectEnabled) "01" else "00",
                ""
            )
            return fields.joinToString(",")
        }

        /**
         * 小米 `Constants.m` / `getThirdPartyBatteryState` / `MiLink` 电量数组格式：
         * `[leftLevel, rightLevel, boxLevel, leftCharge, rightCharge, boxCharge]`
         */
        fun toXiaomiThirdPartyBatteryArray(): Array<String> = arrayOf(
            if (leftBattery.isValid) leftBattery.level.toString() else "-1",
            if (rightBattery.isValid) rightBattery.level.toString() else "-1",
            if (boxBattery.isValid) boxBattery.level.toString() else "-1",
            if (leftBattery.charging) "1" else "0",
            if (rightBattery.charging) "1" else "0",
            if (boxBattery.charging) "1" else "0"
        )
    }

    /**
     * 将收到的欢律 `Packet` 应用到 `OppoHeadsetState`。若关键状态发生变化返回 `true`。
     */
    fun applyIncomingPacket(
        packet: Packet,
        state: OppoHeadsetState,
        batteryRadix: Int = 1
    ): Boolean {
        val data = packet.payload
        if (data.isEmpty()) return false
        var changed = false

        when (packet.baseCommand) {
            CMD_GET_PID -> {
                if (packet.isResponse && data[0].toInt() == 0 && data.size >= 3) {
                    val raw = data.copyOfRange(1, data.size)
                    val pidStr = parseAsciiOrHexPid(raw)
                    if (pidStr.isNotEmpty() && pidStr != state.productId) {
                        state.productId = pidStr
                        changed = true
                    }
                }
            }

            CMD_GET_FIRMWARE_VERSION -> {
                if (packet.isResponse && data[0].toInt() == 0 && data.size > 1) {
                    val ver = decodePrintableString(data, 1)
                    if (ver.isNotEmpty() && ver != state.firmwareVersion) {
                        state.firmwareVersion = ver
                        changed = true
                    }
                }
            }

            CMD_GET_COLOR_ID -> {
                if (packet.isResponse && data[0].toInt() == 0 && data.size >= 2) {
                    val cid = data[1].toInt() and 0xFF
                    if (cid in 0..16 && cid != state.colorId) {
                        state.colorId = cid
                        changed = true
                    }
                }
            }

            CMD_GET_BATTERY, CMD_NOTIFY_BATTERY -> {
                val offset = if (packet.isResponse) {
                    if (data[0].toInt() != 0) return false
                    1
                } else 0
                if (parseBatteryPayload(data, offset, state, batteryRadix)) {
                    changed = true
                }
            }

            CMD_NOTIFY_EAR_STATUS -> {
                val offset = if (packet.isResponse) {
                    if (data[0].toInt() != 0) return false
                    1
                } else 0
                if (parseEarStatusPayload(data, offset, state)) {
                    changed = true
                }
            }

            CMD_GET_NOISE_REDUCTION -> {
                val offset = if (packet.isResponse) {
                    if (data[0].toInt() != 0) return false
                    1
                } else 0
                if (parseNoiseReductionPayload(data, offset, state)) {
                    changed = true
                }
            }

            CMD_NOTIFY_NOISE_REDUCTION -> {
                // 0x0204 在现代欢律固件中承载多种主动上报子事件，按首字节 subTag 分发
                if (parseMultiplexedNotify0204(data, state, batteryRadix)) {
                    changed = true
                }
            }

            CMD_GET_FEATURE_SWITCH, CMD_NOTIFY_FEATURE_SWITCH -> {
                val offset = if (packet.isResponse) {
                    if (data[0].toInt() != 0) return false
                    1
                } else 0
                if (parseFeatureSwitchPayload(data, offset, state)) {
                    changed = true
                }
            }

            CMD_GET_EQUALIZER_MODE -> {
                if (packet.isResponse && data[0].toInt() == 0 && data.size >= 2) {
                    val eq = data[1].toInt() and 0xFF
                    if (eq != state.eqModeIndex) {
                        state.eqModeIndex = eq
                        changed = true
                    }
                }
            }

            CMD_NOTIFY_PUBLIC_EVENT -> {
                // 0x0206 多合一通知：部分新固件把电量/降噪状态通过 TLV 子事件主动推送
                if (tryParseCompositeNotification(data, state, batteryRadix)) {
                    changed = true
                }
            }
        }

        if (changed) {
            state.lastUpdatedMs = System.currentTimeMillis()
        }
        return changed
    }

    private fun parseBatteryPayload(
        data: ByteArray,
        offset: Int,
        state: OppoHeadsetState,
        batteryRadix: Int
    ): Boolean {
        if (offset >= data.size) return false
        val count = data[offset].toInt() and 0xFF
        if (count <= 0 || offset + 1 + count * 2 > data.size) return false
        var changed = false
        var p = offset + 1
        repeat(count) {
            val devType = data[p].toInt() and 0xFF
            val raw = data[p + 1].toInt() and 0xFF
            val charging = (raw and 0x80) != 0
            var level = raw and 0x7F
            if (level in 0..10 && batteryRadix == 10) {
                level = (level * 10).coerceAtMost(100)
            }
            val bat = if (level in 0..100) EarBattery(level, charging) else EarBattery(-1, false)
            when (devType) {
                DEV_LEFT -> if (state.leftBattery != bat) {
                    state.leftBattery = bat
                    changed = true
                }
                DEV_RIGHT -> if (state.rightBattery != bat) {
                    state.rightBattery = bat
                    changed = true
                }
                DEV_BOX -> if (state.boxBattery != bat) {
                    state.boxBattery = bat
                    changed = true
                }
            }
            p += 2
        }
        return changed
    }

    /**
     * `StatusInfo(offset, payload)` 位语义（由 `classes3.dex` 反汇编精确验证）：
     * - `bit 0 == 0` -> 在盒内 (`inBox = (flags & 0x01) == 0`)
     * - `bit 1 == 1` -> 佩戴入耳 (`inEar = (flags & 0x02) != 0`)
     * - `bit 2 == 0` -> 盒盖关闭 (`coverOpen = (flags & 0x04) != 0`)
     */
    private fun parseEarStatusPayload(data: ByteArray, offset: Int, state: OppoHeadsetState): Boolean {
        if (offset >= data.size) return false
        val count = data[offset].toInt() and 0xFF
        if (count <= 0 || offset + 1 + count * 2 > data.size) return false
        var changed = false
        var p = offset + 1
        repeat(count) {
            val devType = data[p].toInt() and 0xFF
            val flags = data[p + 1].toInt() and 0xFF
            val inBox = (flags and 0x01) == 0
            val inEar = (flags and 0x02) != 0
            val coverOpen = (flags and 0x04) != 0
            when (devType) {
                DEV_LEFT -> {
                    if (state.leftInBox != inBox || state.leftInEar != inEar || state.boxCoverOpen != coverOpen) {
                        state.leftInBox = inBox
                        state.leftInEar = inEar
                        state.boxCoverOpen = coverOpen
                        changed = true
                    }
                }
                DEV_RIGHT -> {
                    if (state.rightInBox != inBox || state.rightInEar != inEar || state.boxCoverOpen != coverOpen) {
                        state.rightInBox = inBox
                        state.rightInEar = inEar
                        state.boxCoverOpen = coverOpen
                        changed = true
                    }
                }
                DEV_BOX -> {
                    if (state.boxCoverOpen != coverOpen) {
                        state.boxCoverOpen = coverOpen
                        changed = true
                    }
                }
            }
            p += 2
        }
        return changed
    }

    private fun parseNoiseReductionPayload(data: ByteArray, offset: Int, state: OppoHeadsetState): Boolean {
        if (offset >= data.size) return false
        // 格式 A: [count=1, type, value...] 或 格式 B: [type, value...]
        val typePos = if (data[offset].toInt() == 1 && offset + 2 < data.size &&
            (data[offset + 1].toInt() in listOf(1, 2, 3, 4, 5))
        ) {
            offset + 1
        } else {
            offset
        }
        if (typePos + 1 >= data.size) return false
        val type = data[typePos].toInt() and 0xFF
        val v = data[typePos + 1].toInt() and 0xFF

        val oldMode = state.miuiAncMode
        val oldHex = state.miuiAncLevelHex

        when (type) {
            1, 5 -> {
                // Bitmask: bit0 = Off (pIdx 0), bit1 = ANC On (pIdx 1), bit2 = Transparency (pIdx 2)
                when {
                    (v and (1 shl 1)) != 0 -> {
                        state.miuiAncMode = MIUI_ANC_ON
                        if (!state.miuiAncLevelHex.startsWith("01")) {
                            state.miuiAncLevelHex = oppoSubToMiuiAncHex(state.oppoAncSubIndex)
                        }
                    }
                    (v and (1 shl 2)) != 0 -> {
                        state.miuiAncMode = MIUI_ANC_TRANSPARENT
                        state.miuiAncLevelHex = "0200"
                    }
                    (v and (1 shl 0)) != 0 -> {
                        state.miuiAncMode = MIUI_ANC_OFF
                        state.miuiAncLevelHex = "0000"
                    }
                }
            }
            2, 4 -> {
                // 子档位 protocolIndex:
                // 3 = 关闭, 8 = 通透, 7 = 智能动态, 4 = 深度, 5 = 中度, 6 = 轻度
                when (v) {
                    3, 0 -> {
                        state.miuiAncMode = MIUI_ANC_OFF
                        state.miuiAncLevelHex = "0000"
                    }
                    8, 2 -> {
                        state.miuiAncMode = MIUI_ANC_TRANSPARENT
                        state.miuiAncLevelHex = "0200"
                    }
                    4, 5, 6, 7, 1 -> {
                        state.miuiAncMode = MIUI_ANC_ON
                        if (v in 4..7) state.oppoAncSubIndex = v
                        state.miuiAncLevelHex = oppoSubToMiuiAncHex(state.oppoAncSubIndex)
                    }
                }
            }
        }
        return state.miuiAncMode != oldMode || state.miuiAncLevelHex != oldHex
    }

    private fun parseFeatureSwitchPayload(data: ByteArray, offset: Int, state: OppoHeadsetState): Boolean {
        if (offset >= data.size) return false
        val count = data[offset].toInt() and 0xFF
        if (count <= 0 || offset + 1 + count * 2 > data.size) return false
        var changed = false
        var p = offset + 1
        repeat(count) {
            val fid = data[p].toInt() and 0xFF
            val enabled = (data[p + 1].toInt() and 0xFF) == 1
            when (fid) {
                FEATURE_ID_WEAR_DETECTION -> if (state.wearDetectEnabled != enabled) {
                    state.wearDetectEnabled = enabled
                    changed = true
                }
                FEATURE_ID_GAME_MODE -> if (state.gameModeEnabled != enabled) {
                    state.gameModeEnabled = enabled
                    changed = true
                }
                FEATURE_ID_DUAL_CONNECT -> if (state.dualConnectEnabled != enabled) {
                    state.dualConnectEnabled = enabled
                    changed = true
                }
                FEATURE_ID_HIGH_QUALITY_AUDIO -> if (state.hiResEnabled != enabled) {
                    state.hiResEnabled = enabled
                    changed = true
                }
            }
            p += 2
        }
        return changed
    }

    private fun parseMultiplexedNotify0204(
        data: ByteArray,
        state: OppoHeadsetState,
        batteryRadix: Int
    ): Boolean {
        if (data.isEmpty()) return false
        val subTag = data[0].toInt() and 0xFF
        return when (subTag) {
            0x01 -> {
                if (isValidTlvPairList(data, 1)) {
                    parseBatteryPayload(data, 1, state, batteryRadix)
                } else {
                    parseNoiseReductionPayload(data, 0, state)
                }
            }
            0x02 -> {
                if (isValidTlvPairList(data, 1)) {
                    parseEarStatusPayload(data, 1, state)
                } else {
                    parseNoiseReductionPayload(data, 0, state)
                }
            }
            0x03 -> {
                if (isValidTlvPairList(data, 1)) {
                    parseFeatureSwitchPayload(data, 1, state)
                } else {
                    parseNoiseReductionPayload(data, 0, state)
                }
            }
            0x06, 0xF4 -> false // 配对主机列表 / CapSensor JSON 调试遥测，忽略且避免误解析
            else -> {
                if (data.size >= 2 && data[1] == '{'.code.toByte()) {
                    false
                } else {
                    parseNoiseReductionPayload(data, 0, state)
                }
            }
        }
    }

    private fun isValidTlvPairList(data: ByteArray, offset: Int): Boolean {
        if (offset + 2 >= data.size) return false
        val count = data[offset].toInt() and 0xFF
        if (count !in 1..8) return false
        return offset + 1 + count * 2 <= data.size
    }

    private fun tryParseCompositeNotification(
        data: ByteArray,
        state: OppoHeadsetState,
        batteryRadix: Int
    ): Boolean {
        if (data.size < 3) return false
        // 兼容部分固件将电量直接附在 [subEventId, count=3, 1, batL, 2, batR, 3, batBox]
        if (data.size >= 8 && (data[1].toInt() and 0xFF) in 2..3 && (data[2].toInt() and 0xFF) in 1..3) {
            if (parseBatteryPayload(data, 1, state, batteryRadix)) return true
        }
        return false
    }

    // ==================== 小米 <-> 欢律 降噪档位映射 ====================

    /**
     * 小米设置页 `changeAncMode(mode)` -> OPPO 顶层 `protocolIndex`：
     * - 小米 `0` (关闭) -> OPPO `0`
     * - 小米 `1` (降噪) -> OPPO `1`
     * - 小米 `2` (通透) -> OPPO `2`
     */
    fun miuiAncModeToOppoTopIndex(miuiMode: Int): Int = when (miuiMode) {
        MIUI_ANC_ON -> 1
        MIUI_ANC_TRANSPARENT -> 2
        else -> 0
    }

    /**
     * 小米设置页 `changeAncLevel(levelHex)` -> OPPO 降噪子档位 `protocolIndex`：
     * - `"0103"` / `"0104"` (自适应 / 智能抗风噪) -> `7` (智能动态降噪)
     * - `"0102"` (深度降噪) -> `4`
     * - `"0100"` (均衡降噪) -> `5` (中度降噪)
     * - `"0101"` (轻度降噪) -> `6`
     * - `"0200"` / `"0201"` (通透) -> `8`
     * - `"0000"` (关闭) -> `3`
     */
    fun miuiAncHexToOppoSubIndex(levelHex: String): Int = when (levelHex) {
        "0103", "0104" -> 7
        "0102" -> 4
        "0100" -> 5
        "0101" -> 6
        "0200", "0201" -> 8
        else -> 3
    }

    fun oppoSubToMiuiAncHex(subIndex: Int): String = when (subIndex) {
        7 -> "0103"
        4 -> "0102"
        5 -> "0100"
        6 -> "0101"
        8 -> "0200"
        else -> "0102"
    }

    private fun parseAsciiOrHexPid(raw: ByteArray): String {
        val printable = raw.all { it in 0x30..0x39 || it in 0x41..0x46 || it in 0x61..0x66 }
        if (printable && raw.size >= 4) {
            return String(raw, StandardCharsets.US_ASCII).trim().uppercase(Locale.ROOT)
        }
        // 3 字节二进制 PID (例如 0x06, 0x7C, 0x10 -> "067C10") 或小端反转兼容
        if (raw.size == 3) {
            val be = toHex(raw)
            if (OppoDeviceCatalog.findByProductId(be) != null) return be
            val le = toHex(byteArrayOf(raw[2], raw[1], raw[0]))
            if (OppoDeviceCatalog.findByProductId(le) != null) return le
            return be
        }
        if (raw.size == 2) {
            val leVal = readUInt16LE(raw, 0)
            return String.format(Locale.ROOT, "%04X", leVal)
        }
        return toHex(raw)
    }

    private fun decodePrintableString(src: ByteArray, startOffset: Int): String {
        val sb = StringBuilder()
        for (i in startOffset until src.size) {
            val c = src[i].toInt() and 0xFF
            if (c == 0) break
            if (c in 0x20..0x7E) sb.append(c.toChar())
        }
        return sb.toString().trim()
    }

    fun toHex(bytes: ByteArray, maxBytes: Int = 64): String {
        val limit = bytes.size.coerceAtMost(maxBytes)
        val sb = StringBuilder(limit * 2 + 4)
        for (i in 0 until limit) {
            sb.append(String.format(Locale.ROOT, "%02X", bytes[i].toInt() and 0xFF))
        }
        if (bytes.size > limit) sb.append("...")
        return sb.toString()
    }

    fun readUInt16LE(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    fun writeUInt16LE(value: Int, buf: ByteArray, offset: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
