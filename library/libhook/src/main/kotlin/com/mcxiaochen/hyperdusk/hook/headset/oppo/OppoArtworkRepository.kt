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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.net.Uri
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * OPPO（欢律系）官方透明高清贴图仓库与离线矢量兜底渲染器。
 *
 * - 优先使用 `oppo_devices.json` 内置的官方 CDN 透明 PNG URL 按需拉取并持久化缓存至本地；
 * - 对未收录的新款型号，支持按 `productId + color` 动态签名请求欢律云端资源接口获取官方贴图；
 * - 未开启在线拉取或处于离线环境时，自动使用 Canvas 渲染高清抗锯齿透明 TWS 耳机与充电盒兜底贴图，确保全链路 UI 零破图。
 */
object OppoArtworkRepository {

    private const val API_BASE = "https://iot-earbuds-cn.heytapmobi.com/"
    private const val HMAC_KEY = "&*%earphone-OP7u3423**%$"
    private const val DIR_NAME = "hyperdusk_oppo_artwork"

    const val SLOT_HERO = 0
    const val SLOT_LEFT = 1
    const val SLOT_RIGHT = 2
    const val SLOT_BOX = 3

    private val downloadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HyperDusk-OppoArtwork").apply { isDaemon = true }
    }
    private val inflightKeys = ConcurrentHashMap.newKeySet<String>()
    private val activeColorByPid = ConcurrentHashMap<String, Int>()

    fun updateActiveColor(productId: String, colorId: Int) {
        if (productId.isBlank()) return
        activeColorByPid[productId.trim().uppercase(Locale.ROOT)] = colorId.coerceIn(0, 16)
    }

    fun getActiveColor(productId: String): Int =
        activeColorByPid[productId.trim().uppercase(Locale.ROOT)] ?: 0

    /**
     * 供 `HeadsetBinder.getDeviceInfo(deviceId)` 返回资源版本标识：
     * 当官方高清透明贴图下载落盘后版本号自动从 `png:fallback_<color>` 切换为 `png:official_<color>`，
     * 触发 `MiuiHeadsetAnimation` 自动重新拉取并替换兜底贴图。
     */
    fun getArtworkVersionTag(context: Context?, virtualDeviceId: String): String {
        val model = OppoDeviceCatalog.findByVirtualDeviceId(virtualDeviceId)
        if (context == null || model == null) return "png:fallback_0"
        val colorId = getActiveColor(model.productId)
        val dir = File(File(context.filesDir, DIR_NAME), "${model.productId}_$colorId")
        val officialHero = File(dir, slotFileName(SLOT_HERO, official = true))
        return if (officialHero.isFile && officialHero.length() > 128L) {
            "png:official_$colorId"
        } else {
            "png:fallback_$colorId"
        }
    }

    /**
     * 供 `HeadsetProvider.openFile` 与设置页动画读取指定槽位 PNG 文件。
     * 若官方贴图尚未缓存完成，立即返回本地生成的高清透明兜底 PNG，并在后台触发异步拉取。
     */
    fun getArtworkFile(
        context: Context,
        virtualDeviceId: String,
        slotIndex: Int,
        onDownloaded: (() -> Unit)? = null
    ): File? {
        val model = OppoDeviceCatalog.findByVirtualDeviceId(virtualDeviceId) ?: return null
        val colorId = getActiveColor(model.productId)
        val normalizedSlot = when (slotIndex) {
            1 -> SLOT_LEFT
            2 -> SLOT_RIGHT
            3 -> SLOT_BOX
            else -> SLOT_HERO
        }
        val dir = File(File(context.filesDir, DIR_NAME), "${model.productId}_$colorId")
        if (!dir.exists()) dir.mkdirs()

        val officialFile = File(dir, slotFileName(normalizedSlot, official = true))
        if (officialFile.isFile && officialFile.length() > 128L) {
            return officialFile
        }

        // 若允许在线拉取官方高清贴图，异步触发下载
        if (HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_OPPO_HEADSET_ARTWORK, false)) {
            ensureOfficialArtworkAsync(context, model, colorId, onDownloaded)
        }

        val fallbackFile = File(dir, slotFileName(normalizedSlot, official = false))
        if (!fallbackFile.isFile || fallbackFile.length() <= 128L) {
            generateFallbackPng(fallbackFile, normalizedSlot, colorId)
        }
        return if (fallbackFile.isFile) fallbackFile else null
    }

    /**
     * 供超级岛 / 焦点通知（`miui.focus.pic_earphone`）直接获取缩放后的透明 `Icon`，
     * 避免跨进程 `FileProvider` 授权遗漏并严格控制 Binder Parcel 体积。
     */
    fun getFocusNotificationIcon(context: Context, virtualDeviceId: String): Icon? {
        val file = getArtworkFile(context, virtualDeviceId, SLOT_HERO) ?: return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val targetPx = 192
            val bmp = if (raw.width > targetPx || raw.height > targetPx) {
                val ratio = minOf(targetPx.toFloat() / raw.width, targetPx.toFloat() / raw.height)
                val w = (raw.width * ratio).toInt().coerceAtLeast(1)
                val h = (raw.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(raw, w, h, true).also {
                    if (it !== raw) raw.recycle()
                }
            } else {
                raw
            }
            Icon.createWithBitmap(bmp)
        }.getOrNull()
    }

    fun ensureOfficialArtworkAsync(
        context: Context,
        model: OppoDeviceCatalog.OppoDeviceModel,
        colorId: Int,
        onComplete: (() -> Unit)? = null
    ) {
        if (!HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_OPPO_HEADSET_ARTWORK, false)) {
            return
        }
        val key = "${model.productId}_$colorId"
        val dir = File(File(context.filesDir, DIR_NAME), key)
        val heroOfficial = File(dir, slotFileName(SLOT_HERO, official = true))
        if (heroOfficial.isFile && heroOfficial.length() > 128L) return
        if (!inflightKeys.add(key)) return

        val appCtx = context.applicationContext ?: context
        downloadExecutor.execute {
            try {
                if (!dir.exists()) dir.mkdirs()
                var urls = model.artworkForColor(colorId)
                var cover = model.coverUrl

                if ((urls == null || urls.bestHeroUrl(cover).isEmpty()) && !model.productId.startsWith("GEN")) {
                    val dynamic = fetchArtworkUrlsFromCloud(model.productId, colorId)
                    if (dynamic != null) {
                        urls = dynamic
                        if (cover.isEmpty()) cover = dynamic.coverUrl
                    }
                }

                val heroUrl = urls?.bestHeroUrl(cover) ?: cover
                if (heroUrl.isBlank()) return@execute

                val heroBytes = downloadValidPngBytes(heroUrl) ?: return@execute
                writeAtomically(File(dir, slotFileName(SLOT_HERO, official = true)), heroBytes)

                val boxUrl = urls?.bestBoxUrl(cover).orEmpty()
                val boxBytes = if (boxUrl.isNotEmpty() && boxUrl != heroUrl) {
                    downloadValidPngBytes(boxUrl) ?: heroBytes
                } else heroBytes
                writeAtomically(File(dir, slotFileName(SLOT_BOX, official = true)), boxBytes)

                val leftUrl = urls?.leftUrl.orEmpty()
                if (leftUrl.isNotEmpty()) {
                    downloadValidPngBytes(leftUrl)?.let {
                        writeAtomically(File(dir, slotFileName(SLOT_LEFT, official = true)), it)
                    }
                }
                val rightUrl = urls?.rightUrl.orEmpty()
                if (rightUrl.isNotEmpty()) {
                    downloadValidPngBytes(rightUrl)?.let {
                        writeAtomically(File(dir, slotFileName(SLOT_RIGHT, official = true)), it)
                    }
                }

                runCatching {
                    val uri = Uri.parse("content://${HyperDuskKeys.XIAOMI_HEADSET_RES_AUTHORITY}/headset_resource_update/${model.virtualDeviceId}")
                    appCtx.contentResolver.notifyChange(uri, null)
                }
                onComplete?.invoke()
            } catch (_: Throwable) {
            } finally {
                inflightKeys.remove(key)
            }
        }
    }

    private fun fetchArtworkUrlsFromCloud(
        productId: String,
        colorId: Int
    ): OppoDeviceCatalog.ColorArtworkUrls? {
        val pid = productId.trim().uppercase(Locale.ROOT)
        var coverUrl = ""
        runCatching {
            val coverReq = JSONObject().apply {
                put("platform", "android")
                put("channel", "2")
                put("versionCode", "3018000")
                put("productId", pid)
            }.toString()
            val coverResp = postSignedJson("v1/earphone/firmwareCoverImage", coverReq)
            val arr = coverResp?.optJSONArray("data")
            if (arr != null && arr.length() > 0) {
                coverUrl = arr.optJSONObject(0)?.optString("listCoverImage", "").orEmpty()
            }
        }

        val imgList = JSONArray()
        for (c in listOf(colorId, 0, 1, 2)) {
            imgList.put(JSONObject().apply {
                put("productId", pid)
                put("language", "zh-CN")
                put("color", c.toString())
            })
        }
        val imgReq = JSONObject().apply {
            put("platform", "android")
            put("channel", "2")
            put("versionCode", "3018000")
            put("imageInfoList", imgList)
        }.toString()
        val imgResp = postSignedJson("v1/earphone/firmwareImage", imgReq)
        val dataArr = imgResp?.optJSONArray("data")
        if (dataArr != null) {
            for (i in 0 until dataArr.length()) {
                val it = dataArr.optJSONObject(i) ?: continue
                val box = it.optString("boxImage", "")
                val conn = it.optString("connectedImage", "")
                val left = it.optString("leftEarImage", "")
                val right = it.optString("rightEarImage", "")
                val cov = it.optString("coverImage", "").ifEmpty { coverUrl }
                if (box.isNotEmpty() || conn.isNotEmpty() || cov.isNotEmpty()) {
                    return OppoDeviceCatalog.ColorArtworkUrls(
                        connectedUrl = conn,
                        boxUrl = box,
                        leftUrl = left,
                        rightUrl = right,
                        coverUrl = cov
                    )
                }
            }
        }
        return if (coverUrl.isNotEmpty()) {
            OppoDeviceCatalog.ColorArtworkUrls(coverUrl = coverUrl)
        } else null
    }

    private fun postSignedJson(endpoint: String, jsonBody: String): JSONObject? {
        return runCatching {
            val mac = Mac.getInstance("HmacSHA1")
            mac.init(SecretKeySpec(HMAC_KEY.toByteArray(StandardCharsets.UTF_8), "HmacSHA1"))
            val signBytes = mac.doFinal(jsonBody.toByteArray(StandardCharsets.UTF_8))
            val signHex = signBytes.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xFF) }

            val conn = (URL(API_BASE + endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("appid", "earphone")
                setRequestProperty("ts", System.currentTimeMillis().toString())
                setRequestProperty("nonce", UUID.randomUUID().toString())
                setRequestProperty("sv", "v1")
                setRequestProperty("sign", signHex)
            }
            conn.outputStream.use { it.write(jsonBody.toByteArray(StandardCharsets.UTF_8)) }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val text = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            JSONObject(text)
        }.getOrNull()
    }

    private fun downloadValidPngBytes(urlStr: String): ByteArray? {
        if (!urlStr.startsWith("https://")) return null
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 10000
                instanceFollowRedirects = true
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val bytes = conn.inputStream.use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(chunk)
                    if (n <= 0) break
                    total += n
                    if (total > 4 * 1024 * 1024) return null // 安全上限 4MB
                    buffer.write(chunk, 0, n)
                }
                buffer.toByteArray()
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            bytes
        }.getOrNull()
    }

    private fun writeAtomically(dest: File, bytes: ByteArray) {
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        FileOutputStream(tmp).use {
            it.write(bytes)
            it.fd.sync()
        }
        if (dest.exists()) dest.delete()
        tmp.renameTo(dest)
    }

    private fun slotFileName(slot: Int, official: Boolean): String {
        val prefix = if (official) "official" else "fallback"
        return when (slot) {
            SLOT_LEFT -> "${prefix}_left.png"
            SLOT_RIGHT -> "${prefix}_right.png"
            SLOT_BOX -> "${prefix}_box.png"
            else -> "${prefix}_hero.png"
        }
    }

    /**
     * 离线高清抗锯齿透明 PNG 兜底渲染器（鹅卵石充电盒 + 柄式真无线耳机，随 `colorId` 自适应珠光白 / 夜影灰配色）。
     */
    private fun generateFallbackPng(targetFile: File, slot: Int, colorId: Int) {
        runCatching {
            val size = 440
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.TRANSPARENT)

            val isDark = colorId == 2 || colorId == 3
            val cTop = if (isDark) Color.rgb(74, 78, 86) else Color.rgb(248, 250, 253)
            val cBot = if (isDark) Color.rgb(42, 45, 52) else Color.rgb(218, 224, 233)
            val cStroke = if (isDark) Color.argb(110, 255, 255, 255) else Color.argb(90, 140, 152, 170)
            val cLed = Color.rgb(72, 214, 132)

            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 80f, 0f, 370f, cTop, cBot, Shader.TileMode.CLAMP)
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
                color = cStroke
            }
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(28, 0, 0, 0)
            }

            fun drawBud(cx: Float, cy: Float, isLeft: Boolean, scale: Float = 1f) {
                val dir = if (isLeft) -1f else 1f
                // 耳柄
                val stemRect = RectF(
                    cx - 16f * scale,
                    cy - 10f * scale,
                    cx + 16f * scale,
                    cy + 118f * scale
                )
                canvas.drawRoundRect(stemRect, 16f * scale, 16f * scale, bodyPaint)
                canvas.drawRoundRect(stemRect, 16f * scale, 16f * scale, strokePaint)
                // 腔体与耳塞头
                val headRect = RectF(
                    cx - (if (isLeft) 54f else 24f) * scale,
                    cy - 44f * scale,
                    cx + (if (isLeft) 24f else 54f) * scale,
                    cy + 26f * scale
                )
                canvas.drawOval(headRect, bodyPaint)
                canvas.drawOval(headRect, strokePaint)
                val tipRect = RectF(
                    cx + dir * 32f * scale - 18f * scale,
                    cy - 28f * scale,
                    cx + dir * 32f * scale + 18f * scale,
                    cy + 12f * scale
                )
                canvas.drawOval(tipRect, bodyPaint)
            }

            fun drawCase(cx: Float, cy: Float, scale: Float = 1f) {
                val w = 186f * scale
                val h = 148f * scale
                val rect = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
                canvas.drawOval(
                    RectF(cx - w * 0.42f, cy + h * 0.46f, cx + w * 0.42f, cy + h * 0.58f),
                    shadowPaint
                )
                canvas.drawRoundRect(rect, 68f * scale, 68f * scale, bodyPaint)
                canvas.drawRoundRect(rect, 68f * scale, 68f * scale, strokePaint)
                // 开盖分缝线与指示灯
                val seamY = cy - h * 0.12f
                canvas.drawLine(rect.left + 14f * scale, seamY, rect.right - 14f * scale, seamY, strokePaint)
                val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cLed }
                canvas.drawCircle(cx, cy + h * 0.08f, 4.5f * scale, ledPaint)
            }

            when (slot) {
                SLOT_LEFT -> drawBud(235f, 195f, isLeft = true, scale = 1.45f)
                SLOT_RIGHT -> drawBud(205f, 195f, isLeft = false, scale = 1.45f)
                SLOT_BOX -> drawCase(220f, 225f, scale = 1.28f)
                else -> {
                    drawCase(220f, 265f, scale = 1.02f)
                    drawBud(132f, 135f, isLeft = true, scale = 0.92f)
                    drawBud(308f, 135f, isLeft = false, scale = 0.92f)
                }
            }

            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            writeAtomically(targetFile, out.toByteArray())
        }
    }
}
