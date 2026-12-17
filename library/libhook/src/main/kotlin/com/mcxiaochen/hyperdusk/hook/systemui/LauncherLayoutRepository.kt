package com.mcxiaochen.hyperdusk.hook.systemui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import io.github.libxposed.api.XposedModule
import java.io.File
import java.lang.reflect.Method
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.min

/**
 * `SystemUI` 同进程桌面布局数据与 HyperOS 4 主题图标缓存仓库。
 *
 * 特性：
 *  - 读取 `content://com.miui.home.launcher.settings/screens` 与 `/favorites`（含 Deep Shortcut `icon` BLOB）；
 *  - 512 槽位单键 `LruCache` 彻底避免 200+ 应用互相驱逐，并支持未命中即时补载；
 *  - 接入系统原生 `miui.content.res.IconCustomizer` 实时同步 HyperOS 4 当前主题图标与超椭圆遮罩。
 */
internal class LauncherLayoutRepository(
    private val module: XposedModule,
    private val context: Context,
) {

    data class StyledIcon(
        val bitmap: Bitmap,
        val isPreStyled: Boolean,
    )

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hyperdusk-launcher-repo").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val launcherApps: LauncherApps? = context.getSystemService(LauncherApps::class.java)
    private val snapshotRef = AtomicReference(LauncherSnapshot.EMPTY)
    private val dirty = AtomicBoolean(true)
    private val loading = AtomicBoolean(false)
    private val observerRegistered = AtomicBoolean(false)

    @Volatile
    private var lastLayoutSignature: Long = 0L

    @Volatile
    private var lastSyncCheckMs: Long = 0L

    private data class LoadedLayout(
        val snapshot: LauncherSnapshot,
        val signature: Long,
        val changed: Boolean,
        val hasMissingShortcutBlob: Boolean,
    )

    /** 单键 512 槽位缓存，轻松容纳全桌面 + 全部大小文件夹 200+ 应用且永不自驱逐。 */
    private val iconCache = object : LruCache<String, StyledIcon>(ICON_CACHE_CAPACITY) {
        override fun sizeOf(key: String, value: StyledIcon): Int = 1
    }

    /** 数据库 `favorites.icon` BLOB（用于 Deep Shortcut 如游戏加速 / Antigravity / LSPosed）。 */
    private val shortcutIconBlobs = ConcurrentHashMap<Long, ByteArray>()

    /** HyperOS 4 原生 `miui.content.res.IconCustomizer` 反射缓存。 */
    private val iconCustomizerInit = AtomicBoolean(false)

    @Volatile
    private var getHyperIcon6Method: Method? = null

    @Volatile
    private var getCustomizedIcon6Method: Method? = null

    @Volatile
    private var getCustomizedIcon4Method: Method? = null

    @Volatile
    private var generateIconStyleMethod: Method? = null

    @Volatile
    private var isDefaultIconMethod: Method? = null

    private data class DynamicClockAssets(
        val bg0: Bitmap,
        val dial1: Bitmap,
        val hourHand: Bitmap,
        val minuteHand: Bitmap,
    )

    private val clockAssetsInit = AtomicBoolean(false)

    @Volatile
    private var dynamicClockAssets: DynamicClockAssets? = null

    @Volatile
    private var onDataChanged: (() -> Unit)? = null

    fun setOnDataChangedListener(listener: (() -> Unit)?) {
        onDataChanged = listener
    }

    fun startAndWarmup() {
        ensureIconCustomizerResolved()
        registerObserverOnce()
        refreshAsync(force = true)
    }

    fun getSnapshot(): LauncherSnapshot {
        val current = snapshotRef.get()
        if (dirty.get() || current.pages.isEmpty()) {
            refreshAsync(force = false)
        }
        return current
    }

    /**
     * 触发下沉瞬间执行毫秒级轻量元数据同步校验（不含 `icon` BLOB）：
     * HyperOS 4 Rust 桌面直接写入 `launcher4x7.db-wal` 且不触发 `ContentObserver`，
     * 本方法实时读取最新 WAL 标量行并比对 64-bit 结构签名——无变化时零分配直接返回，
     * 一旦检测到大文件夹拖动、小文件夹改动或桌面增删移动即当场 0 延迟更新快照。
     */
    fun getFreshSnapshotSync(): LauncherSnapshot {
        val current = snapshotRef.get()
        val nowMs = SystemClock.uptimeMillis()
        if (current.pages.isNotEmpty() && !dirty.get() && (nowMs - lastSyncCheckMs) < SYNC_CHECK_MIN_INTERVAL_MS) {
            return current
        }
        val t0 = SystemClock.elapsedRealtime()
        return try {
            lastSyncCheckMs = nowMs
            val result = loadFromProvider(includeBlobs = false)
            if (result.changed) {
                snapshotRef.set(result.snapshot)
                lastLayoutSignature = result.signature
                dirty.set(false)
                val syncMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                val totalSlots = result.snapshot.pages.sumOf { it.slots.size }
                module.log(
                    Log.INFO,
                    TAG,
                    "icon_pulldown: layout synced live (changed=true, pages=${result.snapshot.pages.size}, " +
                        "slots=$totalSlots, missingBlob=${result.hasMissingShortcutBlob}, syncMs=${syncMs}ms)",
                )
                if (result.hasMissingShortcutBlob) {
                    refreshAsync(force = true)
                }
                result.snapshot
            } else {
                dirty.set(false)
                current
            }
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: live metadata sync failed, using cached snapshot", t)
            current
        }
    }

    /** 优先命中缓存，偶发未命中时即时同步加载并写入缓存，彻底杜绝单字占位（日历按当日键自动刷新）。 */
    fun getOrLoadIcon(app: LauncherAppItem): StyledIcon? {
        val key = cacheKeyFor(app)
        iconCache.get(key)?.let { return it }
        val loaded = loadStyledIcon(context.packageManager, app) ?: return null
        iconCache.put(key, loaded)
        return loaded
    }

    private fun cacheKeyFor(app: LauncherAppItem): String {
        if (app.packageName == PKG_CALENDAR || app.packageName == PKG_XIAOMI_CALENDAR) {
            val cal = Calendar.getInstance()
            val y = cal.get(Calendar.YEAR)
            val d = cal.get(Calendar.DAY_OF_YEAR)
            return "${app.iconCacheKey}|cal:$y-$d"
        }
        if (app.packageName == PKG_DESKCLOCK) {
            val cal = Calendar.getInstance()
            val h = cal.get(Calendar.HOUR_OF_DAY)
            val m = cal.get(Calendar.MINUTE)
            return "${app.iconCacheKey}|clk:$h-$m"
        }
        return app.iconCacheKey
    }

    /** 按应用标题在指定屏（优先）或全局快照中反查 [LauncherAppItem]。 */
    fun findAppByTitle(
        title: String,
        preferredPage: LauncherScreenPage? = null,
        snapshot: LauncherSnapshot = snapshotRef.get(),
    ): LauncherAppItem? {
        val needle = title.trim()
        if (needle.isEmpty()) return null
        if (preferredPage != null) {
            findAppInPage(preferredPage, needle)?.let { return it }
        }
        snapshot.dockApps.firstOrNull { it.title.equals(needle, ignoreCase = true) }?.let { return it }
        for (page in snapshot.pages) {
            if (page === preferredPage) continue
            findAppInPage(page, needle)?.let { return it }
        }
        return null
    }

    /** 按文件夹标题与可见子 App 列表精准匹配原生已展开文件夹对应的子 App 列表。 */
    fun findFolderChildren(
        folderTitle: String,
        visibleAppTitles: List<String>,
        snapshot: LauncherSnapshot = snapshotRef.get(),
    ): List<LauncherAppItem> {
        val allFolders = ArrayList<Pair<String, List<LauncherAppItem>>>()
        for (page in snapshot.pages) {
            for (slot in page.slots) {
                when (slot) {
                    is LauncherSlot.SmallFolderSlot -> allFolders.add(slot.title to slot.children)
                    is LauncherSlot.BigFolderSlot -> allFolders.add(slot.title to slot.children)
                    else -> Unit
                }
            }
        }
        if (allFolders.isEmpty()) return emptyList()

        val visibleSet = visibleAppTitles.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        var best: List<LauncherAppItem>? = null
        var bestScore = -1
        for ((title, children) in allFolders) {
            var score = 0
            if (folderTitle.isNotBlank() && title.equals(folderTitle.trim(), ignoreCase = true)) {
                score += 100
            }
            if (visibleSet.isNotEmpty()) {
                score += children.count { it.title.trim().lowercase() in visibleSet } * 10
            }
            if (score > bestScore) {
                bestScore = score
                best = children
            }
        }
        return if (bestScore > 0) best.orEmpty() else emptyList()
    }

    private fun findAppInPage(page: LauncherScreenPage, needle: String): LauncherAppItem? {
        for (slot in page.slots) {
            when (slot) {
                is LauncherSlot.AppSlot -> {
                    if (slot.app.title.equals(needle, ignoreCase = true)) return slot.app
                }
                is LauncherSlot.BigFolderSlot -> {
                    slot.children.firstOrNull { it.title.equals(needle, ignoreCase = true) }?.let { return it }
                }
                is LauncherSlot.SmallFolderSlot -> {
                    slot.children.firstOrNull { it.title.equals(needle, ignoreCase = true) }?.let { return it }
                }
            }
        }
        return null
    }

    fun refreshAsync(force: Boolean) {
        if (!force && !dirty.get() && snapshotRef.get().pages.isNotEmpty()) return
        if (!loading.compareAndSet(false, true)) return
        executor.execute {
            try {
                ensureIconCustomizerResolved()
                val loaded = loadFromProvider(includeBlobs = true)
                snapshotRef.set(loaded.snapshot)
                lastLayoutSignature = loaded.signature
                lastSyncCheckMs = SystemClock.uptimeMillis()
                dirty.set(false)
                val cachedCount = preloadIcons(loaded.snapshot)
                val totalSlots = loaded.snapshot.pages.sumOf { it.slots.size }
                module.log(
                    Log.INFO,
                    TAG,
                    "icon_pulldown: launcher layout loaded (pages=${loaded.snapshot.pages.size}, slots=$totalSlots, " +
                        "dock=${loaded.snapshot.dockApps.size}, icons=$cachedCount, blobs=${shortcutIconBlobs.size}, " +
                        "hyperIcon6=${getHyperIcon6Method != null}, custom6=${getCustomizedIcon6Method != null})",
                )
                mainHandler.post { onDataChanged?.invoke() }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "icon_pulldown: load launcher layout failed", t)
            } finally {
                loading.set(false)
            }
        }
    }

    private fun ensureIconCustomizerResolved() {
        if (!iconCustomizerInit.compareAndSet(false, true)) return
        val cls = context.classLoader.findClassOrNull(CLASS_ICON_CUSTOMIZER)
            ?: ClassLoader.getSystemClassLoader().findClassOrNull(CLASS_ICON_CUSTOMIZER)
        if (cls == null) {
            module.log(Log.INFO, TAG, "icon_pulldown: IconCustomizer not found, using G2 squircle fallback")
            return
        }
        val sixArgParams = arrayOf<Class<*>>(
            Context::class.java,
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType!!,
            ApplicationInfo::class.java,
            Boolean::class.javaPrimitiveType!!,
        )
        // HyperOS 4 官方总入口：依次走 MarketIconCustomizer -> 多层 AdaptiveIcon 主题 -> className=null 包级回退
        getHyperIcon6Method = cls.findMethodOrNull("getIcon", sixArgParams)
        getCustomizedIcon6Method = cls.findMethodOrNull("getCustomizedIcon", sixArgParams)
        getCustomizedIcon4Method = cls.findMethodOrNull(
            "getCustomizedIcon",
            arrayOf(Context::class.java, String::class.java, String::class.java, Drawable::class.java),
        )
        generateIconStyleMethod = cls.findMethodOrNull(
            "generateIconStyleDrawable",
            arrayOf(Drawable::class.java),
        )
        val helperCls = context.classLoader.findClassOrNull(CLASS_MIUI_THEME_HELPER)
            ?: ClassLoader.getSystemClassLoader().findClassOrNull(CLASS_MIUI_THEME_HELPER)
        isDefaultIconMethod = helperCls?.findMethodOrNull("isDefaultIcon")
    }

    private fun registerObserverOnce() {
        if (!observerRegistered.compareAndSet(false, true)) return
        try {
            val observer = object : ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) {
                    dirty.set(true)
                    refreshAsync(force = true)
                }
            }
            context.contentResolver.registerContentObserver(URI_FAVORITES, true, observer)
            context.contentResolver.registerContentObserver(URI_SCREENS, true, observer)
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: register ContentObserver failed", t)
        }
    }

    private fun loadFromProvider(includeBlobs: Boolean): LoadedLayout {
        val cr = context.contentResolver
        var sig = FNV_OFFSET_BASIS
        val screenOrders = LinkedHashMap<Long, Int>()
        cr.query(URI_SCREENS, PROJECTION_SCREENS_META, null, null, "screenOrder ASC")?.use { c ->
            val idIdx = c.getColumnIndex("_id")
            val orderIdx = c.getColumnIndex("screenOrder")
            while (c.moveToNext()) {
                if (idIdx < 0) continue
                val sid = c.getLong(idIdx)
                val order = if (orderIdx >= 0) c.getInt(orderIdx) else screenOrders.size
                screenOrders[sid] = order
                sig = mixSig(sig, sid)
                sig = mixSig(sig, order.toLong())
            }
        }

        data class RawRow(
            val id: Long,
            val itemType: Int,
            val container: Long,
            val screen: Long,
            val cellX: Int,
            val cellY: Int,
            val spanX: Int,
            val spanY: Int,
            val title: String,
            val intentUri: String,
        )

        val rows = ArrayList<RawRow>(256)
        val freshBlobs = if (includeBlobs) HashMap<Long, ByteArray>() else null
        var hasMissingShortcutBlob = false
        val favProjection = if (includeBlobs) null else PROJECTION_FAVORITES_META
        cr.query(URI_FAVORITES, favProjection, null, null, null)?.use { c ->
            val idIdx = c.getColumnIndex("_id")
            val typeIdx = c.getColumnIndex("itemType")
            val containerIdx = c.getColumnIndex("container")
            val screenIdx = c.getColumnIndex("screen")
            val xIdx = c.getColumnIndex("cellX")
            val yIdx = c.getColumnIndex("cellY")
            val sxIdx = c.getColumnIndex("spanX")
            val syIdx = c.getColumnIndex("spanY")
            val titleIdx = c.getColumnIndex("title")
            val intentIdx = c.getColumnIndex("intent")
            val iconIdx = if (includeBlobs) c.getColumnIndex("icon") else -1
            while (c.moveToNext()) {
                if (idIdx < 0 || typeIdx < 0 || containerIdx < 0) continue
                val rowId = c.getLong(idIdx)
                val type = c.getInt(typeIdx)
                val container = c.getLong(containerIdx)
                val screen = if (screenIdx >= 0) c.getLong(screenIdx) else -1L
                val cellX = if (xIdx >= 0) c.getInt(xIdx) else 0
                val cellY = if (yIdx >= 0) c.getInt(yIdx) else 0
                val spanX = if (sxIdx >= 0) c.getInt(sxIdx).coerceAtLeast(1) else 1
                val spanY = if (syIdx >= 0) c.getInt(syIdx).coerceAtLeast(1) else 1
                val title = if (titleIdx >= 0) (c.getString(titleIdx) ?: "") else ""
                val intentUri = if (intentIdx >= 0) (c.getString(intentIdx) ?: "") else ""

                if (includeBlobs) {
                    if (iconIdx >= 0 && (type == ITEM_TYPE_SHORTCUT || type == ITEM_TYPE_DEEP_SHORTCUT)) {
                        val blob = try {
                            c.getBlob(iconIdx)
                        } catch (_: Throwable) {
                            null
                        }
                        if (blob != null && blob.isNotEmpty()) {
                            freshBlobs?.put(rowId, blob)
                        }
                    }
                } else if (type == ITEM_TYPE_SHORTCUT || type == ITEM_TYPE_DEEP_SHORTCUT) {
                    if (!shortcutIconBlobs.containsKey(rowId)) {
                        hasMissingShortcutBlob = true
                    }
                }

                sig = mixSig(sig, rowId)
                sig = mixSig(sig, type.toLong())
                sig = mixSig(sig, container)
                sig = mixSig(sig, screen)
                sig = mixSig(sig, ((cellX and 0xFFFF) shl 16).toLong() or (cellY and 0xFFFF).toLong())
                sig = mixSig(sig, ((spanX and 0xFFFF) shl 16).toLong() or (spanY and 0xFFFF).toLong())
                sig = mixSig(sig, title.hashCode().toLong())
                sig = mixSig(sig, intentUri.hashCode().toLong())

                rows.add(
                    RawRow(
                        id = rowId,
                        itemType = type,
                        container = container,
                        screen = screen,
                        cellX = cellX,
                        cellY = cellY,
                        spanX = spanX,
                        spanY = spanY,
                        title = title,
                        intentUri = intentUri,
                    ),
                )
            }
        }
        if (freshBlobs != null) {
            shortcutIconBlobs.clear()
            shortcutIconBlobs.putAll(freshBlobs)
        }

        val currentSnapshot = snapshotRef.get()
        if (!includeBlobs && lastLayoutSignature != 0L && sig == lastLayoutSignature && currentSnapshot.pages.isNotEmpty()) {
            return LoadedLayout(
                snapshot = currentSnapshot,
                signature = sig,
                changed = false,
                hasMissingShortcutBlob = hasMissingShortcutBlob,
            )
        }

        val folderChildrenMap = HashMap<Long, MutableList<LauncherAppItem>>()
        val dockApps = ArrayList<LauncherAppItem>()

        for (r in rows) {
            if (!isAppItemType(r.itemType)) continue
            val app = toAppItem(r.id, r.title, r.intentUri, r.cellX, r.cellY, r.container) ?: continue
            when {
                r.container > 0L -> folderChildrenMap.getOrPut(r.container) { ArrayList() }.add(app)
                r.container == CONTAINER_HOTSEAT -> dockApps.add(app)
            }
        }
        // HyperOS 4 favorites 表约定：文件夹子项 (container > 0) 的 cellX 为 0..N-1 线性顺序，
        // cellY 为应用拖入文件夹前的历史桌面行号残留，必须严格按 cellX ASC（同值按 _id ASC）排序。
        folderChildrenMap.values.forEach { list ->
            list.sortWith(compareBy<LauncherAppItem> { it.cellX }.thenBy { it.id })
        }
        dockApps.sortBy { it.cellX }

        val screenSlots = HashMap<Long, MutableList<LauncherSlot>>()
        for (r in rows) {
            if (r.container != CONTAINER_DESKTOP) continue
            val slot: LauncherSlot? = when {
                isAppItemType(r.itemType) -> {
                    toAppItem(r.id, r.title, r.intentUri, r.cellX, r.cellY, r.container)
                        ?.let { LauncherSlot.AppSlot(it) }
                }
                r.itemType == ITEM_TYPE_SMALL_FOLDER -> {
                    val children = folderChildrenMap[r.id].orEmpty()
                    if (children.isEmpty()) null else LauncherSlot.SmallFolderSlot(
                        id = r.id,
                        title = resolveFolderTitle(r.title),
                        cellX = r.cellX,
                        cellY = r.cellY,
                        children = children,
                    )
                }
                r.itemType == ITEM_TYPE_BIG_FOLDER_2X2 || r.itemType == ITEM_TYPE_BIG_FOLDER_2X1 -> {
                    val children = folderChildrenMap[r.id].orEmpty()
                    if (children.isEmpty()) null else LauncherSlot.BigFolderSlot(
                        id = r.id,
                        title = resolveFolderTitle(r.title),
                        cellX = r.cellX,
                        cellY = r.cellY,
                        spanX = r.spanX.coerceAtLeast(2),
                        spanY = if (r.itemType == ITEM_TYPE_BIG_FOLDER_2X2) r.spanY.coerceAtLeast(2) else 1,
                        children = children,
                    )
                }
                else -> null
            }
            if (slot != null) {
                screenSlots.getOrPut(r.screen) { ArrayList() }.add(slot)
            }
        }

        val orderedScreenIds = if (screenOrders.isNotEmpty()) {
            screenOrders.entries.sortedBy { it.value }.map { it.key }
        } else {
            screenSlots.keys.sorted()
        }

        val pages = orderedScreenIds.mapIndexedNotNull { idx, sid ->
            val slots = screenSlots[sid].orEmpty()
                .sortedWith(compareBy<LauncherSlot> { it.cellY }.thenBy { it.cellX })
            if (slots.isEmpty()) return@mapIndexedNotNull null
            val maxCol = slots.maxOf { it.cellX + it.spanX }.coerceAtLeast(4)
            val maxRow = slots.maxOf { it.cellY + it.spanY }.coerceAtLeast(6)
            LauncherScreenPage(
                screenId = sid,
                screenOrder = screenOrders[sid] ?: idx,
                cols = maxCol,
                rows = maxRow,
                slots = slots,
            )
        }

        val snapshot = LauncherSnapshot(
            pages = pages,
            dockApps = dockApps,
            loadedAtMs = SystemClock.uptimeMillis(),
        )
        return LoadedLayout(
            snapshot = snapshot,
            signature = sig,
            changed = true,
            hasMissingShortcutBlob = hasMissingShortcutBlob,
        )
    }

    private fun mixSig(hash: Long, value: Long): Long = (hash xor value) * FNV_PRIME

    private fun toAppItem(
        id: Long,
        rawTitle: String,
        intentUri: String,
        cellX: Int,
        cellY: Int,
        container: Long,
    ): LauncherAppItem? {
        if (intentUri.isBlank()) return null
        val pkg = extractPackageName(intentUri)
        if (pkg.isBlank()) return null
        val title = rawTitle.ifBlank { resolveAppLabel(pkg) }
        return LauncherAppItem(
            id = id,
            title = title,
            packageName = pkg,
            intentUri = intentUri,
            cellX = cellX,
            cellY = cellY,
            container = container,
        )
    }

    private fun extractPackageName(intentUri: String): String = try {
        val intent = Intent.parseUri(intentUri, 0)
        intent.component?.packageName ?: intent.`package` ?: ""
    } catch (_: Throwable) {
        ""
    }

    private fun resolveAppLabel(pkg: String): String = try {
        val pm = context.packageManager
        val appInfo = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(appInfo).toString()
    } catch (_: Throwable) {
        pkg
    }

    private fun resolveFolderTitle(raw: String): String {
        if (raw.isBlank()) return "文件夹"
        if (raw.startsWith("com.miui.home:string/")) {
            val resName = raw.removePrefix("com.miui.home:string/")
            try {
                val homeRes = context.packageManager.getResourcesForApplication(HyperDuskKeys.PKG_HOME)
                val resId = homeRes.getIdentifier(resName, "string", HyperDuskKeys.PKG_HOME)
                if (resId != 0) return homeRes.getString(resId)
            } catch (_: Throwable) {
                // fall through
            }
            return when {
                resName.contains("tools") -> "实用工具"
                resName.contains("game") -> "游戏"
                resName.contains("hot") -> "热门应用"
                resName.contains("security") -> "安全"
                else -> "文件夹"
            }
        }
        return raw
    }

    private fun preloadIcons(snapshot: LauncherSnapshot): Int {
        val pm = context.packageManager
        val allApps = LinkedHashMap<String, LauncherAppItem>(256)
        for (page in snapshot.pages) {
            for (slot in page.slots) {
                when (slot) {
                    is LauncherSlot.AppSlot -> allApps[slot.app.iconCacheKey] = slot.app
                    is LauncherSlot.SmallFolderSlot -> slot.children.forEach { allApps[it.iconCacheKey] = it }
                    is LauncherSlot.BigFolderSlot -> slot.children.forEach { allApps[it.iconCacheKey] = it }
                }
            }
        }
        snapshot.dockApps.forEach { allApps[it.iconCacheKey] = it }

        var count = 0
        for (app in allApps.values) {
            val key = cacheKeyFor(app)
            if (iconCache.get(key) != null) {
                count++
                continue
            }
            val styled = loadStyledIcon(pm, app)
            if (styled != null) {
                iconCache.put(key, styled)
                count++
            }
        }
        return count
    }

    private fun loadStyledIcon(pm: PackageManager, app: LauncherAppItem): StyledIcon? {
        val parsedIntent = try {
            Intent.parseUri(app.intentUri, 0)
        } catch (_: Throwable) {
            null
        }
        val shortcutId = parsedIntent?.getStringExtra(EXTRA_SHORTCUT_ID)
        val shortcutPkg = parsedIntent?.`package` ?: parsedIntent?.component?.packageName ?: app.packageName

        // 1. Deep Shortcut（如 LSPosed / 游戏加速 / Antigravity）：
        //    优先通过系统 LauncherApps#getShortcuts + getShortcutIconDrawable 实时获取高清图标，
        //    避免因 favorites.icon 未透出而误回退到宿主包（如 SukiSU）图标。
        if (!shortcutId.isNullOrBlank() && shortcutPkg.isNotBlank()) {
            val deepDr = loadDeepShortcutDrawable(shortcutPkg, shortcutId)
            if (deepDr != null) {
                val styledDr = tryStyleShortcutDrawable(deepDr)
                return if (styledDr != null) {
                    StyledIcon(drawableToNormalizedBitmap(styledDr, ICON_CACHE_PX), isPreStyled = true)
                } else {
                    StyledIcon(drawableToNormalizedBitmap(deepDr, ICON_CACHE_PX), isPreStyled = false)
                }
            }
        }

        // 2. 其次解码数据库 favorites.icon BLOB（通常已为带超椭圆的成品 PNG）
        val blob = shortcutIconBlobs[app.id]
        if (blob != null && blob.isNotEmpty()) {
            val rawBmp = try {
                BitmapFactory.decodeByteArray(blob, 0, blob.size)
            } catch (_: Throwable) {
                null
            }
            if (rawBmp != null) {
                val baseDr = BitmapDrawable(context.resources, rawBmp)
                val hasAlphaCorners = hasTransparentCorners(rawBmp)
                return if (hasAlphaCorners) {
                    StyledIcon(drawableToNormalizedBitmap(baseDr, ICON_CACHE_PX), isPreStyled = true)
                } else {
                    val styledDr = tryStyleShortcutDrawable(baseDr)
                    if (styledDr != null) {
                        StyledIcon(drawableToNormalizedBitmap(styledDr, ICON_CACHE_PX), isPreStyled = true)
                    } else {
                        StyledIcon(drawableToNormalizedBitmap(baseDr, ICON_CACHE_PX), isPreStyled = false)
                    }
                }
            }
        }

        // 3. 系统日历实时当天星期与日期图标（支持 com.android.calendar 与 com.xiaomi.calendar）
        if ((app.packageName == PKG_CALENDAR || app.packageName == PKG_XIAOMI_CALENDAR) && isDefaultIconTheme()) {
            return renderDynamicCalendarIcon(ICON_CACHE_PX)
        }

        // 3.5 系统时钟实时当前时针/分针图标（默认主题下读取官方 dynamicicons 深色表盘图层）
        if (app.packageName == PKG_DESKCLOCK && isDefaultIconTheme()) {
            renderDynamicClockIcon(ICON_CACHE_PX)?.let { return it }
        }

        // 4. 普通与系统应用解析组件信息
        var pkg = app.packageName
        var cls: String? = null
        val component = parsedIntent?.component
        if (component != null) {
            pkg = component.packageName
            cls = component.className
        }

        // 4.1 关键优先级：先以 resId=0, appInfo=null 查「用户当前主题包 → 官方 miui_mod_icons（88 个 HyperOS 4 系统图标）」。
        //     反编译 IconCustomizer.java:1062 实锤：若直接传非零 resid，默认主题会在 getAdaptiveIcon 第 2 步
        //     被系统 APK 内部古老的 AdaptiveIconDrawable 短路截胡，导致完全跳过 /product/media/theme/miui_mod_icons/！
        val themeOrModDr = tryGetThemeOrModIcon(pkg, cls)
            ?: (if (cls != null) tryGetThemeOrModIcon(pkg, null) else null)
        if (themeOrModDr != null) {
            return wrapResolvedDrawable(themeOrModDr)
        }

        // 4.2 非主题/内置系统图标的普通第三方应用：走完整 6 参 IconCustomizer.getIcon（含 ai_icon 高清超分与 MIUI 样式化）
        val activityInfo: ActivityInfo? = try {
            if (component != null) {
                pm.getActivityInfo(component, 0)
            } else if (parsedIntent != null) {
                pm.resolveActivity(parsedIntent, 0)?.activityInfo
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
        val appInfo: ApplicationInfo? = activityInfo?.applicationInfo ?: try {
            pm.getApplicationInfo(pkg, 0)
        } catch (_: Throwable) {
            null
        }
        val iconResId = activityInfo?.iconResource?.takeIf { it != 0 } ?: (appInfo?.icon ?: 0)
        val isPkgIcon = activityInfo == null || activityInfo.icon == 0

        val hyperDr = tryGetHyperOsIcon6(pkg, cls, iconResId, appInfo, isPkgIcon)
            ?: tryGetHyperOsIcon6(pkg, null, appInfo?.icon ?: iconResId, appInfo, true)
        if (hyperDr != null) {
            return wrapResolvedDrawable(hyperDr)
        }

        // 5. 次选：系统原生 ActivityInfo.loadIcon(pm)（经 MIUI ApplicationPackageManager 主题管线）
        val pmLoadedDr: Drawable? = try {
            activityInfo?.loadIcon(pm)
        } catch (_: Throwable) {
            null
        } ?: try {
            val densityDpi = context.resources.displayMetrics.densityDpi
            if (parsedIntent != null && launcherApps != null) {
                launcherApps.resolveActivity(parsedIntent, Process.myUserHandle())?.getIcon(densityDpi)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } ?: try {
            if (component != null) pm.getActivityIcon(component) else pm.getApplicationIcon(pkg)
        } catch (_: Throwable) {
            try {
                pm.getApplicationIcon(pkg)
            } catch (_: Throwable) {
                null
            }
        }

        // 6. 兜底 4 参 IconCustomizer（先按包级 className=null 查主题，再兜底原图样式化）
        val customPkgDr = tryGetHyperOsCustomizedIcon4(pkg, null, pmLoadedDr)
        if (customPkgDr != null) {
            return wrapResolvedDrawable(customPkgDr)
        }
        val base = pmLoadedDr ?: return null
        val generated = tryStyleShortcutDrawable(base)
        return if (generated != null) {
            wrapResolvedDrawable(generated)
        } else {
            StyledIcon(drawableToNormalizedBitmap(base, ICON_CACHE_PX), isPreStyled = false)
        }
    }

    /** 将系统/主题返回的 Drawable 统一转换为归一化位图，并准确区分是否已带超椭圆透明裁切。 */
    private fun wrapResolvedDrawable(drawable: Drawable): StyledIcon {
        val bmp = drawableToNormalizedBitmap(drawable, ICON_CACHE_PX)
        val alreadyClipped = drawable !is AdaptiveIconDrawable && hasTransparentCorners(bmp)
        return StyledIcon(bmp, isPreStyled = alreadyClipped)
    }

    /** 按 HyperOS 4 视觉语言实时渲染当天「周X / 日」日历图标（跨零点自动刷新）。 */
    private fun renderDynamicCalendarIcon(sizePx: Int): StyledIcon {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, sizePx.toFloat(),
                Color.rgb(252, 253, 255),
                Color.rgb(239, 242, 249),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), bgPaint)

        val cal = Calendar.getInstance()
        val weekNames = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
        val dowIdx = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY).coerceIn(0, 6)
        val weekText = weekNames[dowIdx]
        val dayText = cal.get(Calendar.DAY_OF_MONTH).toString()

        val weekPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(68, 120, 245)
            textSize = sizePx * 0.21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(26, 28, 34)
            textSize = sizePx * 0.48f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        val cx = sizePx * 0.5f
        val weekCenterY = sizePx * 0.27f
        val weekBaseline = weekCenterY - (weekPaint.descent() + weekPaint.ascent()) * 0.5f
        canvas.drawText(weekText, cx, weekBaseline, weekPaint)

        val dayCenterY = sizePx * 0.65f
        val dayBaseline = dayCenterY - (dayPaint.descent() + dayPaint.ascent()) * 0.5f
        canvas.drawText(dayText, cx, dayBaseline, dayPaint)

        return StyledIcon(bmp, isPreStyled = false)
    }

    /** 读取官方 `/product/media/theme/default/dynamicicons` 原生深色表盘图层，按系统当前时间绘制实时时针/分针。 */
    private fun renderDynamicClockIcon(sizePx: Int): StyledIcon? {
        val assets = ensureDynamicClockAssets() ?: return null
        val canvasSize = 351f
        val composed = Bitmap.createBitmap(351, 351, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(composed)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // 1. 银灰金属背景层 + 深色刻度表盘层（居中于 351×351）
        canvas.drawBitmap(assets.bg0, null, Rect(0, 0, 351, 351), paint)
        canvas.drawBitmap(assets.dial1, null, Rect(0, 0, 351, 351), paint)

        val cal = Calendar.getInstance()
        val hour12 = cal.get(Calendar.HOUR)
        val minute = cal.get(Calendar.MINUTE)
        val minuteAngle = minute * 6f
        val hourAngle = hour12 * 30f + minute * 0.5f

        val cx = canvasSize * 0.5f
        val cy = canvasSize * 0.5f

        // 2. 分针与时针按官方 manifest.xml 参数旋转绘制（pivotX=w/2, pivotY=h/2 居中于 351/2）
        fun drawHand(hand: Bitmap, degrees: Float) {
            canvas.save()
            canvas.rotate(degrees, cx, cy)
            val left = cx - hand.width * 0.5f
            val top = cy - hand.height * 0.5f
            canvas.drawBitmap(hand, left, top, paint)
            canvas.restore()
        }
        drawHand(assets.minuteHand, minuteAngle)
        drawHand(assets.hourHand, hourAngle)

        // 3. 按 AdaptiveIcon 72/108 安全比例裁切中心 235×235 区域并缩放至目标缓存尺寸
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(out)
        val crop = Rect(58, 58, 293, 293)
        outCanvas.drawBitmap(composed, crop, Rect(0, 0, sizePx, sizePx), paint)
        composed.recycle()
        return StyledIcon(out, isPreStyled = false)
    }

    private fun ensureDynamicClockAssets(): DynamicClockAssets? {
        if (clockAssetsInit.compareAndSet(false, true)) {
            dynamicClockAssets = try {
                val zipFile = File(PATH_DEFAULT_DYNAMIC_ICONS)
                if (!zipFile.isFile || !zipFile.canRead()) {
                    null
                } else {
                    ZipFile(zipFile).use { zip ->
                        fun decodeEntry(entryPath: String): Bitmap? {
                            val entry = zip.getEntry(entryPath) ?: return null
                            return zip.getInputStream(entry).use { stream ->
                                BitmapFactory.decodeStream(stream)
                            }
                        }
                        val bg0 = decodeEntry("layer_animating_icons/com.android.deskclock/0/fancy/bg.png")
                        val dial1 = decodeEntry("layer_animating_icons/com.android.deskclock/1/fancy/bg.png")
                        val h = decodeEntry("layer_animating_icons/com.android.deskclock/1/fancy/h.png")
                        val m = decodeEntry("layer_animating_icons/com.android.deskclock/1/fancy/m.png")
                        if (bg0 != null && dial1 != null && h != null && m != null) {
                            DynamicClockAssets(bg0, dial1, h, m)
                        } else {
                            null
                        }
                    }
                }
            } catch (_: Throwable) {
                null
            }
        }
        return dynamicClockAssets
    }

    private fun isDefaultIconTheme(): Boolean {
        val m = isDefaultIconMethod ?: return true
        return try {
            (m.invoke(null) as? Boolean) ?: true
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * 以 `resId = 0, appInfo = null` 仅查询「用户主题包 → 官方 `miui_mod_icons`（88 个 HyperOS 4 系统图标）→
     * 主题商店定制图标」，规避 `IconCustomizer.getAdaptiveIcon` 被 APK 旧版自适应图标短路截胡。
     */
    private fun tryGetThemeOrModIcon(pkg: String, cls: String?): Drawable? {
        // 1. 优先走 getCustomizedIcon(..., 0, null, true)：直接命中用户主题或 /product/media/theme/miui_mod_icons/<pkg>.png
        //    （235×235 全幅成品位图，自带 sIconMapping 如 com.xiaomi.market -> com.miui.supermarket.png）
        val c6 = getCustomizedIcon6Method
        if (c6 != null) {
            try {
                (c6.invoke(null, context, pkg, cls, 0, null, true) as? Drawable)?.let { return it }
            } catch (_: Throwable) {
                // fall through
            }
        }
        // 2. 次选 getIcon(..., 0, null, true)：命中 MarketIconCustomizer 或 dynamic/ 独有多层图标
        val m6 = getHyperIcon6Method
        if (m6 != null) {
            try {
                (m6.invoke(null, context, pkg, cls, 0, null, true) as? Drawable)?.let { return it }
            } catch (_: Throwable) {
                // fall through
            }
        }
        return null
    }

    private fun tryGetHyperOsIcon6(
        pkg: String,
        cls: String?,
        resId: Int,
        appInfo: ApplicationInfo?,
        isPackageIcon: Boolean,
    ): Drawable? {
        if (appInfo == null) return null
        val m6 = getHyperIcon6Method
        if (m6 != null) {
            try {
                (m6.invoke(null, context, pkg, cls, resId, appInfo, isPackageIcon) as? Drawable)?.let { return it }
            } catch (_: Throwable) {
                // fall through
            }
        }
        val c6 = getCustomizedIcon6Method
        if (c6 != null) {
            try {
                (c6.invoke(null, context, pkg, cls, resId, appInfo, isPackageIcon) as? Drawable)?.let { return it }
            } catch (_: Throwable) {
                // fall through
            }
        }
        return null
    }

    private fun loadDeepShortcutDrawable(pkg: String, shortcutId: String): Drawable? {
        val la = launcherApps ?: return null
        return try {
            val query = LauncherApps.ShortcutQuery()
                .setPackage(pkg)
                .setShortcutIds(listOf(shortcutId))
                .setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST,
                )
            val list = la.getShortcuts(query, Process.myUserHandle())
            val info = list?.firstOrNull() ?: return null
            la.getShortcutIconDrawable(info, context.resources.displayMetrics.densityDpi)
        } catch (_: Throwable) {
            null
        }
    }

    private fun hasTransparentCorners(bmp: Bitmap): Boolean {
        if (bmp.width < 8 || bmp.height < 8) return false
        return try {
            val tl = (bmp.getPixel(1, 1) ushr 24) < 32
            val tr = (bmp.getPixel(bmp.width - 2, 1) ushr 24) < 32
            val bl = (bmp.getPixel(1, bmp.height - 2) ushr 24) < 32
            val br = (bmp.getPixel(bmp.width - 2, bmp.height - 2) ushr 24) < 32
            tl && tr && bl && br
        } catch (_: Throwable) {
            false
        }
    }

    private fun tryGetHyperOsCustomizedIcon4(pkg: String, cls: String?, original: Drawable?): Drawable? {
        val m = getCustomizedIcon4Method ?: return null
        return try {
            m.invoke(null, context, pkg, cls, original) as? Drawable
        } catch (_: Throwable) {
            null
        }
    }

    private fun tryStyleShortcutDrawable(base: Drawable): Drawable? {
        val m = generateIconStyleMethod ?: return null
        return try {
            m.invoke(null, base) as? Drawable
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 渲染位图并对主题图标自带的不规则透明留边做正方形居中归一化，
     * 使 1×1 App 图标外框与 1×1 小文件夹 / 2×2 / 2×1 液态玻璃底框在像素边缘严格齐平。
     */
    private fun drawableToNormalizedBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val raw = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val rawCanvas = Canvas(raw)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(rawCanvas)

        val pixels = IntArray(sizePx * sizePx)
        raw.getPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        var minX = sizePx
        var minY = sizePx
        var maxX = -1
        var maxY = -1
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                val alpha = pixels[rowOffset + x] ushr 24
                if (alpha > 16) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX <= minX || maxY <= minY) return raw

        val contentW = maxX - minX + 1
        val contentH = maxY - minY + 1
        val contentSpan = max(contentW, contentH)
        val minMargin = min(min(minX, minY), min(sizePx - 1 - maxX, sizePx - 1 - maxY))
        // 仅在存在明显透明内边距（>= 3px）且内容占比合理时进行裁切归一化，避免误拉伸异形极小图
        if (minMargin < 3 || contentSpan >= sizePx - 3 || contentSpan < (sizePx * 0.45f).toInt()) {
            return raw
        }

        val cx = (minX + maxX + 1) * 0.5f
        val cy = (minY + maxY + 1) * 0.5f
        val half = contentSpan * 0.5f
        val srcLeft = (cx - half).toInt().coerceIn(0, sizePx - 1)
        val srcTop = (cy - half).toInt().coerceIn(0, sizePx - 1)
        val srcRight = (srcLeft + contentSpan).coerceIn(srcLeft + 1, sizePx)
        val srcBottom = (srcTop + contentSpan).coerceIn(srcTop + 1, sizePx)

        val normalized = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val normCanvas = Canvas(normalized)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        normCanvas.drawBitmap(
            raw,
            Rect(srcLeft, srcTop, srcRight, srcBottom),
            Rect(0, 0, sizePx, sizePx),
            paint,
        )
        raw.recycle()
        return normalized
    }

    private fun isAppItemType(itemType: Int): Boolean =
        itemType == ITEM_TYPE_APP || itemType == ITEM_TYPE_SHORTCUT || itemType == ITEM_TYPE_DEEP_SHORTCUT

    private companion object {
        const val TAG = HyperDuskKeys.TAG
        const val CLASS_ICON_CUSTOMIZER = "miui.content.res.IconCustomizer"
        const val CLASS_MIUI_THEME_HELPER = "miui.content.res.MiuiThemeHelper"
        const val PKG_CALENDAR = "com.android.calendar"
        const val PKG_XIAOMI_CALENDAR = "com.xiaomi.calendar"
        const val PKG_DESKCLOCK = "com.android.deskclock"
        const val PATH_DEFAULT_DYNAMIC_ICONS = "/product/media/theme/default/dynamicicons"
        const val EXTRA_SHORTCUT_ID = "shortcut_id"
        val URI_SCREENS: Uri = Uri.parse("content://com.miui.home.launcher.settings/screens")
        val URI_FAVORITES: Uri = Uri.parse("content://com.miui.home.launcher.settings/favorites")

        const val CONTAINER_DESKTOP = -100L
        const val CONTAINER_HOTSEAT = -101L

        const val ITEM_TYPE_APP = 0
        const val ITEM_TYPE_SHORTCUT = 1
        const val ITEM_TYPE_SMALL_FOLDER = 2
        const val ITEM_TYPE_DEEP_SHORTCUT = 14
        const val ITEM_TYPE_BIG_FOLDER_2X2 = 22
        const val ITEM_TYPE_BIG_FOLDER_2X1 = 52

        const val ICON_CACHE_CAPACITY = 512
        const val ICON_CACHE_PX = 196
        const val SYNC_CHECK_MIN_INTERVAL_MS = 250L
        const val FNV_OFFSET_BASIS = -3750763034362895579L
        const val FNV_PRIME = 1099511628211L

        val PROJECTION_SCREENS_META = arrayOf("_id", "screenOrder")
        val PROJECTION_FAVORITES_META = arrayOf(
            "_id",
            "itemType",
            "container",
            "screen",
            "cellX",
            "cellY",
            "spanX",
            "spanY",
            "title",
            "intent",
        )
    }
}
