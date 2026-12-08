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
import android.bluetooth.BluetoothDevice
import android.os.ParcelUuid
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 欢律（OPPO / OnePlus / Realme）全系耳机特征库与动态协议识别器。
 *
 * - 内置从欢律白名单提取的 85+ 款型号特征与官方高清贴图 CDN 映射（`oppo_devices.json`）；
 * - 对未收录的新款欢律系耳机，基于蓝牙 SDP UUID（`0000079a-...` / `00001107-...`）自动启用通用协议栈。
 */
object OppoDeviceCatalog {

    val UUID_HEYMELODY_PRIMARY: UUID = UUID.fromString("0000079A-D102-11E1-9B23-00025B00A5A5")
    val UUID_HEYMELODY_LEGACY: UUID = UUID.fromString("00001107-D102-11E1-9B23-00025B00A5A5")
    val UUID_HEYMELODY_ALT: UUID = UUID.fromString("DF21FE2C-2515-4FDB-8886-F12C4D67927C")

    private val KNOWN_HEYMELODY_UUIDS = setOf(
        UUID_HEYMELODY_PRIMARY,
        UUID_HEYMELODY_LEGACY,
        UUID_HEYMELODY_ALT
    )

    data class AncSubMode(
        val protocolIndex: Int,
        val modeType: Int
    )

    data class AncTopMode(
        val protocolIndex: Int,
        val modeType: Int,
        val children: List<AncSubMode>
    )

    data class ColorArtworkUrls(
        val connectedUrl: String = "",
        val boxUrl: String = "",
        val leftUrl: String = "",
        val rightUrl: String = "",
        val coverUrl: String = ""
    ) {
        fun bestHeroUrl(fallbackCover: String): String =
            connectedUrl.ifEmpty { boxUrl.ifEmpty { coverUrl.ifEmpty { fallbackCover } } }

        fun bestLeftUrl(fallbackCover: String): String =
            leftUrl.ifEmpty { bestHeroUrl(fallbackCover) }

        fun bestRightUrl(fallbackCover: String): String =
            rightUrl.ifEmpty { bestHeroUrl(fallbackCover) }

        fun bestBoxUrl(fallbackCover: String): String =
            boxUrl.ifEmpty { bestHeroUrl(fallbackCover) }
    }

    data class OppoDeviceModel(
        val productId: String,
        val name: String,
        val brand: String,
        val formType: String,
        val rfcommUuid: UUID,
        val supportSpp: Boolean,
        val batteryRadix: Int,
        val supportsAnc: Boolean,
        val ancModes: List<AncTopMode>,
        val supportsEq: Boolean,
        val eqModes: List<Int>,
        val supportsDualConnect: Boolean,
        val supportsGameMode: Boolean,
        val supportsWearDetect: Boolean,
        val supportsHiRes: Boolean,
        val supportsFindDevice: Boolean,
        val supportsFitTest: Boolean,
        val gestureActions: List<Int>,
        val coverUrl: String,
        val colorImages: Map<Int, ColorArtworkUrls>,
        val isGenericFallback: Boolean = false
    ) {
        val virtualDeviceId: String
            get() = HyperDuskKeys.OPPO_VIRTUAL_DEVICE_ID_PREFIX + productId.uppercase(Locale.ROOT)

        fun artworkForColor(colorId: Int): ColorArtworkUrls? {
            colorImages[colorId]?.let { return it }
            return colorImages.entries.firstOrNull()?.value
        }

        /** 是否支持多档降噪深度调节（如智能动态 / 深度 / 中度 / 轻度）。 */
        fun ancDepthSubModes(): List<AncSubMode> {
            val ancOn = ancModes.firstOrNull { it.protocolIndex == 1 || it.modeType == 5 }
            return ancOn?.children ?: emptyList()
        }
    }

    @Volatile
    private var loaded = false
    private val byProductId = ConcurrentHashMap<String, OppoDeviceModel>()
    private val byNormalizedName = ConcurrentHashMap<String, OppoDeviceModel>()
    private val runtimeAddressToPid = ConcurrentHashMap<String, String>()

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                val stream = OppoDeviceCatalog::class.java.classLoader
                    ?.getResourceAsStream("oppo_devices.json")
                    ?: OppoDeviceCatalog::class.java.getResourceAsStream("/oppo_devices.json")
                if (stream != null) {
                    val jsonText = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use {
                        it.readText()
                    }
                    parseCatalogJson(jsonText)
                }
            } catch (_: Throwable) {
            } finally {
                loaded = true
            }
        }
    }

    private fun parseCatalogJson(jsonText: String) {
        val root = JSONObject(jsonText)
        val arr = root.optJSONArray("models") ?: return
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val pid = obj.optString("id", "").trim().uppercase(Locale.ROOT)
            if (pid.isEmpty()) continue
            val name = obj.optString("name", "OPPO $pid").trim()
            val uuidStr = obj.optString("uuid", UUID_HEYMELODY_PRIMARY.toString()).trim()
            val uuid = runCatching { UUID.fromString(uuidStr) }.getOrDefault(UUID_HEYMELODY_PRIMARY)

            val ancList = mutableListOf<AncTopMode>()
            val ancArr = obj.optJSONArray("ancModes")
            if (ancArr != null) {
                for (j in 0 until ancArr.length()) {
                    val m = ancArr.optJSONObject(j) ?: continue
                    val subs = mutableListOf<AncSubMode>()
                    val subArr = m.optJSONArray("sub")
                    if (subArr != null) {
                        for (k in 0 until subArr.length()) {
                            val s = subArr.optJSONObject(k) ?: continue
                            subs.add(AncSubMode(s.optInt("pIdx", 0), s.optInt("mType", 0)))
                        }
                    }
                    ancList.add(AncTopMode(m.optInt("pIdx", 0), m.optInt("mType", 0), subs))
                }
            }

            val eqList = mutableListOf<Int>()
            val eqArr = obj.optJSONArray("eqModes")
            if (eqArr != null) {
                for (j in 0 until eqArr.length()) eqList.add(eqArr.optInt(j))
            }

            val gestureList = mutableListOf<Int>()
            val gArr = obj.optJSONArray("gestures")
            if (gArr != null) {
                for (j in 0 until gArr.length()) gestureList.add(gArr.optInt(j))
            }

            val colorMap = mutableMapOf<Int, ColorArtworkUrls>()
            val imgsObj = obj.optJSONObject("imgs")
            if (imgsObj != null) {
                val keys = imgsObj.keys()
                while (keys.hasNext()) {
                    val ck = keys.next()
                    val cInt = ck.toIntOrNull() ?: continue
                    val co = imgsObj.optJSONObject(ck) ?: continue
                    colorMap[cInt] = ColorArtworkUrls(
                        connectedUrl = co.optString("conn", ""),
                        boxUrl = co.optString("box", ""),
                        leftUrl = co.optString("left", ""),
                        rightUrl = co.optString("right", ""),
                        coverUrl = co.optString("cover", "")
                    )
                }
            }

            val model = OppoDeviceModel(
                productId = pid,
                name = name,
                brand = obj.optString("brand", "oppo"),
                formType = obj.optString("type", "T1"),
                rfcommUuid = uuid,
                supportSpp = obj.optBoolean("spp", true),
                batteryRadix = obj.optInt("batRadix", 1).coerceAtLeast(1),
                supportsAnc = obj.optBoolean("anc", ancList.isNotEmpty()),
                ancModes = ancList,
                supportsEq = obj.optBoolean("eq", eqList.isNotEmpty()),
                eqModes = eqList,
                supportsDualConnect = obj.optBoolean("dualConn", false),
                supportsGameMode = obj.optBoolean("gameMode", false),
                supportsWearDetect = obj.optBoolean("wearDetect", true),
                supportsHiRes = obj.optBoolean("hiRes", false),
                supportsFindDevice = obj.optBoolean("find", true),
                supportsFitTest = obj.optBoolean("fitTest", false),
                gestureActions = gestureList,
                coverUrl = obj.optString("cover", ""),
                colorImages = colorMap
            )
            byProductId[pid] = model
            byNormalizedName[normalizeName(name)] = model
        }
    }

    fun allModels(): Collection<OppoDeviceModel> {
        ensureLoaded()
        return byProductId.values
    }

    fun bindAddressProductId(address: String?, productId: String?) {
        if (address.isNullOrBlank() || productId.isNullOrBlank()) return
        runtimeAddressToPid[address.uppercase(Locale.ROOT)] = productId.trim().uppercase(Locale.ROOT)
    }

    fun findByProductId(productId: String?): OppoDeviceModel? {
        if (productId.isNullOrBlank()) return null
        ensureLoaded()
        return byProductId[productId.trim().uppercase(Locale.ROOT)]
    }

    fun findByVirtualDeviceId(deviceId: String?): OppoDeviceModel? {
        if (deviceId.isNullOrBlank() || !isOppoVirtualDeviceId(deviceId)) return null
        val pid = deviceId.removePrefix(HyperDuskKeys.OPPO_VIRTUAL_DEVICE_ID_PREFIX)
        return findByProductId(pid) ?: buildGenericModel(pid, "OPPO Wireless Earbuds", UUID_HEYMELODY_PRIMARY)
    }

    fun isOppoVirtualDeviceId(deviceId: String?): Boolean =
        !deviceId.isNullOrBlank() && deviceId.startsWith(HyperDuskKeys.OPPO_VIRTUAL_DEVICE_ID_PREFIX)

    @SuppressLint("MissingPermission")
    fun resolveDevice(device: BluetoothDevice?): OppoDeviceModel? {
        if (device == null) return null
        ensureLoaded()
        val addr = runCatching { device.address?.uppercase(Locale.ROOT) }.getOrNull()
        if (!addr.isNullOrEmpty()) {
            val cachedPid = runtimeAddressToPid[addr]
            if (!cachedPid.isNullOrEmpty()) {
                findByProductId(cachedPid)?.let { return it }
            }
        }

        val uuids = runCatching { device.uuids }.getOrNull()
        val matchedUuid = findHeyMelodyUuid(uuids)
        val rawName = runCatching { device.name }.getOrNull()?.trim().orEmpty()
        val aliasName = runCatching { device.alias }.getOrNull()?.trim().orEmpty()

        // 1. 名称精确或前缀匹配白名单中的 85 款型号
        findByName(rawName)?.let { return it }
        if (aliasName.isNotEmpty() && aliasName != rawName) {
            findByName(aliasName)?.let { return it }
        }

        // 2. 动态 SDP UUID 命中欢律私有通道 -> 构造通用欢律耳机描述（握手后会自动升级为真实 productId 机型）
        if (matchedUuid != null) {
            val displayName = rawName.ifEmpty { aliasName.ifEmpty { "OPPO Earbuds" } }
            val syntheticPid = addr?.replace(":", "")?.takeLast(6) ?: "GENERIC"
            return buildGenericModel(syntheticPid, displayName, matchedUuid)
        }

        // 3. 蓝牙名以 OPPO Enco / OnePlus Buds 开头（尚未完成 SDP 缓存时兜底识别）
        val checkName = rawName.ifEmpty { aliasName }
        if (looksLikeHeyMelodyName(checkName)) {
            val syntheticPid = addr?.replace(":", "")?.takeLast(6) ?: "GENERIC"
            return buildGenericModel(syntheticPid, checkName, UUID_HEYMELODY_PRIMARY)
        }
        return null
    }

    fun findHeyMelodyUuid(uuids: Array<ParcelUuid>?): UUID? {
        if (uuids.isNullOrEmpty()) return null
        for (pu in uuids) {
            val u = pu?.uuid ?: continue
            if (KNOWN_HEYMELODY_UUIDS.contains(u)) {
                return if (u == UUID_HEYMELODY_ALT) UUID_HEYMELODY_PRIMARY else u
            }
        }
        return null
    }

    fun findByName(name: String?): OppoDeviceModel? {
        if (name.isNullOrBlank()) return null
        ensureLoaded()
        val norm = normalizeName(name)
        byNormalizedName[norm]?.let { return it }
        // 处理带后缀的蓝牙名（例如 "OPPO Enco Air4 Pro (辰渊尘)"）
        var best: OppoDeviceModel? = null
        var bestLen = 0
        for ((k, v) in byNormalizedName) {
            if (k.length >= 6 && norm.contains(k) && k.length > bestLen) {
                best = v
                bestLen = k.length
            }
        }
        return best
    }

    private fun looksLikeHeyMelodyName(name: String): Boolean {
        if (name.isBlank()) return false
        val lower = name.lowercase(Locale.ROOT)
        return lower.startsWith("oppo enco") ||
            lower.startsWith("oneplus buds") ||
            lower.startsWith("oneplus nord buds")
    }

    fun buildGenericModel(productId: String, name: String, uuid: UUID): OppoDeviceModel {
        val cleanPid = productId.trim().uppercase(Locale.ROOT).ifEmpty { "GENERIC" }
        return OppoDeviceModel(
            productId = cleanPid,
            name = name,
            brand = "oppo",
            formType = "T1",
            rfcommUuid = uuid,
            supportSpp = true,
            batteryRadix = 1,
            supportsAnc = true,
            ancModes = listOf(
                AncTopMode(1, 5, listOf(AncSubMode(7, 7), AncSubMode(4, 4), AncSubMode(5, 8), AncSubMode(6, 3))),
                AncTopMode(0, 1, listOf(AncSubMode(3, 1))),
                AncTopMode(2, 2, listOf(AncSubMode(8, 2)))
            ),
            supportsEq = true,
            eqModes = listOf(0, 1, 2),
            supportsDualConnect = true,
            supportsGameMode = true,
            supportsWearDetect = true,
            supportsHiRes = false,
            supportsFindDevice = true,
            supportsFitTest = false,
            gestureActions = listOf(1, 2, 3, 6),
            coverUrl = "",
            colorImages = emptyMap(),
            isGenericFallback = true
        )
    }

    private fun normalizeName(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("[\\s_\\-]+"), "")
}
