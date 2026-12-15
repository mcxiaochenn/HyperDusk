package com.mcxiaochen.hyperdusk.hook.systemserver

import android.content.Context
import android.graphics.Rect
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.util.Log
import android.util.SparseArray
import android.view.Display
import android.view.SurfaceControl
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.mcxiaochen.hyperdusk.config.HomeBridgeContract
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findFieldOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookConstructor
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * `system_server` 侧桌面实时语义查询与 `SurfaceControl` 隐身桥接服务。
 *
 * 能力与安全边界：
 *  1. 复用 `WindowManagerService#onTransact` 私有事务码 [HomeBridgeContract.TRANSACTION_BRIDGE]，
 *     严格限制仅允许 `com.android.systemui` 或 `Process.SYSTEM_UID` 调用；
 *  2. 通过 `AccessibilityWindowManager` 直接访问 `com.miui.home` 窗口的
 *     `IAccessibilityInteractionConnection`（~4ms 同步读取），实时获取当前页码、
 *     原生文件夹展开态及每个可见图标的 1px 屏幕坐标，零手动切页；
 *  3. 通过 `SurfaceControl.Transaction` 仅调整 `com.miui.home` 窗口透明度而保留底层实时壁纸，
 *     并内置三重强制恢复兜底：`IBinder.DeathRecipient` + 12s 看门狗 + 窗口失焦/重排保护。
 */
internal object HomeBridgeService {

    private const val TAG = HyperDuskKeys.TAG
    private const val PKG_SYSTEMUI = "com.android.systemui"
    private const val CLASS_WMS = "com.android.server.wm.WindowManagerService"
    private const val CLASS_WINDOW_STATE = "com.android.server.wm.WindowState"
    private const val CLASS_AMS = "com.android.server.accessibility.AccessibilityManagerService"
    private const val CLASS_A11Y_CALLBACK = "android.view.accessibility.IAccessibilityInteractionConnectionCallback"
    private const val CALLBACK_DESCRIPTOR = "android.view.accessibility.IAccessibilityInteractionConnectionCallback"

    private const val RES_WORKSPACE = "com.miui.home:id/workspace"
    private const val RES_SCREEN_CONTENT = "com.miui.home:id/screen_content"
    private const val RES_HOTSEAT = "com.miui.home:id/hotseat"
    private const val RES_ICON = "com.miui.home:id/icon_icon"
    private const val RES_FOLDER = "com.miui.home:id/folder"
    private const val RES_FOLDER_GRID = "com.miui.home:id/folder_grid_view"
    private const val RES_WIDGET_CONTAINER = "com.miui.home:id/widget_container"

    private const val STATE_FLAG_ACCESSIBILITY_ENABLED = 0x1
    private const val FLAG_PREFETCH_DESCENDANTS_BREADTH_FIRST = 4
    private const val FLAG_PREFETCH_UNINTERRUPTIBLE = 32
    private const val SAFETY_RESTORE_TIMEOUT_MS = 12_000L

    private val PAGE_DESC_REGEX = Regex("""(\d+)\D+(\d+)""")

    private val interactionIdSeq = AtomicInteger(10_000)

    @Volatile
    private var wmsInstance: Any? = null

    @Volatile
    private var amsInstance: Any? = null

    @Volatile
    private var a11yWindowManager: Any? = null

    @Volatile
    private var systemContext: Context? = null

    @Volatile
    private var cachedSystemUiUid: Int = -1

    @Volatile
    private var cachedHomeUid: Int = -1

    // ---- SurfaceControl 隐身状态与三重安全兜底 ----

    private val alphaLock = Any()

    @Volatile
    private var targetHomeAlpha: Float = 1f

    @Volatile
    private var activeHomeWindow: Any? = null

    @Volatile
    private var activeDeathToken: IBinder? = null

    @Volatile
    private var activeDeathRecipient: IBinder.DeathRecipient? = null

    private val watchdogThread by lazy {
        HandlerThread("hyperdusk-home-bridge-watchdog").apply { start() }
    }
    private val watchdogHandler by lazy { Handler(watchdogThread.looper) }
    private val safetyRestoreRunnable = Runnable {
        restoreHomeAlphaSafe("watchdog_timeout")
    }

    // ---- 反射方法缓存 ----

    @Volatile
    private var wsGetOwningPackage: Method? = null

    @Volatile
    private var wsGetSurfaceControl: Method? = null

    @Volatile
    private var wsGetPendingTransaction: Method? = null

    @Volatile
    private var wsIsVisible: Method? = null

    @Volatile
    private var a11yCallbackClass: Class<*>? = null

    @Volatile
    private var nodeGetSourceNodeId: Method? = null

    @Volatile
    private var nodeGetChildId: Method? = null

    @Volatile
    private var rootNodeIdValue: Long = Long.MAX_VALUE

    @Volatile
    private var moduleRef: XposedModule? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        moduleRef = module
        cacheAccessibilityReflection(classLoader)
        installWmsHooks(module, classLoader)
        installAmsHooks(module, classLoader)
    }

    private fun cacheAccessibilityReflection(classLoader: ClassLoader) {
        a11yCallbackClass = classLoader.findClassOrNull(CLASS_A11Y_CALLBACK)
        nodeGetSourceNodeId = AccessibilityNodeInfo::class.java.findMethodOrNull("getSourceNodeId")
        nodeGetChildId = AccessibilityNodeInfo::class.java.findMethodOrNull(
            "getChildId",
            arrayOf(Int::class.javaPrimitiveType!!),
        )
        rootNodeIdValue = try {
            val f = AccessibilityNodeInfo::class.java.findFieldOrNull("ROOT_NODE_ID")
            (f?.get(null) as? Long) ?: Long.MAX_VALUE
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
    }

    private fun installWmsHooks(module: XposedModule, classLoader: ClassLoader) {
        val wmsCls = classLoader.findClassOrNull(CLASS_WMS)
        val wsCls = classLoader.findClassOrNull(CLASS_WINDOW_STATE)
        if (wmsCls == null || wsCls == null) {
            module.log(Log.WARN, TAG, "HomeBridgeService skipped: WMS or WindowState not found")
            return
        }

        wsGetOwningPackage = wsCls.findMethodOrNull("getOwningPackage")
        wsGetSurfaceControl = wsCls.findMethodOrNull("getSurfaceControl")
        wsGetPendingTransaction = wsCls.findMethodOrNull("getPendingTransaction")
        wsIsVisible = wsCls.findMethodOrNull("isVisible")

        val onTransact = wmsCls.findMethodOrNull(
            "onTransact",
            arrayOf(
                Int::class.javaPrimitiveType!!,
                Parcel::class.java,
                Parcel::class.java,
                Int::class.javaPrimitiveType!!,
            ),
        )
        if (onTransact != null) {
            module.hookMethod("system_server:WMS#onTransact(HomeBridge)", onTransact) { chain ->
                val code = (chain.getArg(0) as? Int) ?: 0
                if (code == HomeBridgeContract.TRANSACTION_BRIDGE) {
                    wmsInstance = chain.getThisObject()
                    val data = chain.getArg(1) as? Parcel
                    val reply = chain.getArg(2) as? Parcel
                    if (data != null && handleBridgeTransact(data, reply)) {
                        true
                    } else {
                        false
                    }
                } else {
                    chain.proceed()
                }
            }
        } else {
            module.log(Log.WARN, TAG, "HomeBridgeService: WMS#onTransact not found")
        }

        val prepareSurfaces = wsCls.findMethodOrNull("prepareSurfaces")
        if (prepareSurfaces != null) {
            module.hookMethod("system_server:WindowState#prepareSurfaces(HomeAlpha)", prepareSurfaces) { chain ->
                val result = chain.proceed()
                val alpha = targetHomeAlpha
                if (alpha < 0.999f) {
                    val ws = chain.getThisObject()
                    if (ws != null && ws === activeHomeWindow) {
                        applyAlphaInPrepareSurfaces(ws, alpha)
                    }
                }
                result
            }
        }
    }

    private fun installAmsHooks(module: XposedModule, classLoader: ClassLoader) {
        val amsCls = classLoader.findClassOrNull(CLASS_AMS) ?: run {
            module.log(Log.WARN, TAG, "HomeBridgeService: AccessibilityManagerService not found")
            return
        }

        // 1) 捕获 AMS 实例与 mA11yWindowManager
        val ctor = try {
            amsCls.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
        } catch (_: Throwable) {
            amsCls.declaredConstructors.firstOrNull()?.apply { isAccessible = true }
        }
        if (ctor != null) {
            module.hookConstructor("system_server:AMS#<init>(HomeBridge)", ctor) { chain ->
                val res = chain.proceed()
                val ams = chain.getThisObject()
                if (ams != null) {
                    amsInstance = ams
                    a11yWindowManager = ScReflect.fieldValue(ams, "mA11yWindowManager")
                    val ctx = ScReflect.fieldValue(ams, "mContext") as? Context
                    if (ctx != null) systemContext = ctx
                    module.log(
                        Log.INFO,
                        TAG,
                        "HomeBridgeService captured AMS (awm=${a11yWindowManager != null})",
                    )
                }
                res
            }
        }

        // 2) 当功能开启且调用方为 com.miui.home 时，确保 Flutter 语义树处于可查询态（不注册任何无障碍服务）
        val addClient = amsCls.declaredMethods.firstOrNull {
            it.name == "addClient" && it.parameterTypes.size == 2
        }?.apply { isAccessible = true }
        if (addClient != null) {
            val logged = AtomicBoolean(false)
            module.hookMethod("system_server:AMS#addClient(HomeSemantics)", addClient) { chain ->
                val ams = chain.getThisObject()
                if (amsInstance == null && ams != null) {
                    amsInstance = ams
                    a11yWindowManager = ScReflect.fieldValue(ams, "mA11yWindowManager")
                    val ctx = ScReflect.fieldValue(ams, "mContext") as? Context
                    if (ctx != null) systemContext = ctx
                }
                val rawResult = chain.proceed()
                if (rawResult is Long && isIconPullDownEnabled() && isHomeCallerUid(Binder.getCallingUid())) {
                    // Android IntPair: 高 32 位为 relevantEventTypes，低 32 位为 clientState
                    val low = (rawResult and 0xFFFFFFFFL).toInt()
                    if ((low and STATE_FLAG_ACCESSIBILITY_ENABLED) == 0) {
                        val patchedLow = (low or STATE_FLAG_ACCESSIBILITY_ENABLED).toLong() and 0xFFFFFFFFL
                        val patched = (rawResult and -0x100000000L) or patchedLow
                        if (logged.compareAndSet(false, true)) {
                            module.log(Log.INFO, TAG, "HomeBridgeService: enabled on-demand semantics flag for com.miui.home")
                        }
                        patched
                    } else {
                        rawResult
                    }
                } else {
                    rawResult
                }
            }
        }
    }

    private fun handleBridgeTransact(data: Parcel, reply: Parcel?): Boolean {
        val callingUid = Binder.getCallingUid()
        if (!isAuthorizedCaller(callingUid)) {
            return false
        }
        try {
            data.enforceInterface(HomeBridgeContract.DESCRIPTOR)
        } catch (_: Throwable) {
            return false
        }

        val op = data.readInt()
        val identity = Binder.clearCallingIdentity()
        return try {
            when (op) {
                HomeBridgeContract.OP_PING -> {
                    reply?.writeNoException()
                    reply?.writeInt(HomeBridgeContract.BRIDGE_VERSION)
                    reply?.writeInt(if (resolveA11yWindowManager() != null) 1 else 0)
                    true
                }

                HomeBridgeContract.OP_QUERY_HOME_SCENE -> {
                    val scene = queryLiveHomeScene()
                    reply?.writeNoException()
                    writeSceneToParcel(scene, reply)
                    true
                }

                HomeBridgeContract.OP_SET_HOME_ALPHA -> {
                    val alpha = data.readFloat().coerceIn(0f, 1f)
                    val token = data.readStrongBinder()
                    val ok = setHomeSurfaceAlpha(alpha, token)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    true
                }

                HomeBridgeContract.OP_PERFORM_NODE_CLICK -> {
                    val nodeId = data.readLong()
                    val ok = performHomeNodeClick(nodeId)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    true
                }

                else -> false
            }
        } catch (t: Throwable) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService op=$op failed", t)
            reply?.writeNoException()
            reply?.writeInt(0)
            true
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    // ==================== 1. SurfaceControl 隐身控制 ====================

    private fun setHomeSurfaceAlpha(alpha: Float, token: IBinder?): Boolean {
        synchronized(alphaLock) {
            if (alpha >= 0.999f) {
                restoreHomeAlphaLocked("client_restore")
                return true
            }

            val ws = findVisibleHomeWindow() ?: run {
                moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: setHomeAlpha skipped, home window not visible")
                return false
            }
            val sc = getWindowSurfaceControl(ws) ?: return false

            activeHomeWindow = ws
            targetHomeAlpha = alpha
            attachDeathRecipientLocked(token)

            watchdogHandler.removeCallbacks(safetyRestoreRunnable)
            watchdogHandler.postDelayed(safetyRestoreRunnable, SAFETY_RESTORE_TIMEOUT_MS)

            return applySurfaceAlphaImmediate(sc, alpha)
        }
    }

    fun onLauncherLeftForeground(reason: String) {
        if (targetHomeAlpha < 0.999f) {
            restoreHomeAlphaSafe(reason)
        }
    }

    private fun restoreHomeAlphaSafe(reason: String) {
        synchronized(alphaLock) {
            restoreHomeAlphaLocked(reason)
        }
    }

    private fun restoreHomeAlphaLocked(reason: String) {
        watchdogHandler.removeCallbacks(safetyRestoreRunnable)
        detachDeathRecipientLocked()
        val prevAlpha = targetHomeAlpha
        val ws = activeHomeWindow ?: findVisibleHomeWindow()
        targetHomeAlpha = 1f
        activeHomeWindow = null
        if (ws != null) {
            val sc = getWindowSurfaceControl(ws)
            if (sc != null) {
                applySurfaceAlphaImmediate(sc, 1f)
            }
        }
        if (prevAlpha < 0.999f && reason != "client_restore") {
            moduleRef?.log(Log.INFO, TAG, "HomeBridgeService: safety restored launcher alpha=1.0 ($reason)")
        }
    }

    private fun attachDeathRecipientLocked(token: IBinder?) {
        if (token == null || token === activeDeathToken) return
        detachDeathRecipientLocked()
        val recipient = IBinder.DeathRecipient {
            restoreHomeAlphaSafe("caller_binder_died")
        }
        try {
            token.linkToDeath(recipient, 0)
            activeDeathToken = token
            activeDeathRecipient = recipient
        } catch (_: Throwable) {
            // 调用方已死亡，立即恢复
            restoreHomeAlphaLocked("caller_already_dead")
        }
    }

    private fun detachDeathRecipientLocked() {
        val token = activeDeathToken
        val recipient = activeDeathRecipient
        activeDeathToken = null
        activeDeathRecipient = null
        if (token != null && recipient != null) {
            try {
                token.unlinkToDeath(recipient, 0)
            } catch (_: Throwable) {
                // ignore
            }
        }
    }

    private fun applySurfaceAlphaImmediate(sc: SurfaceControl, alpha: Float): Boolean = try {
        if (!sc.isValid) {
            false
        } else {
            SurfaceControl.Transaction().use { t ->
                t.setAlpha(sc, alpha)
                t.apply()
            }
            true
        }
    } catch (t: Throwable) {
        moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: Transaction.setAlpha($alpha) failed", t)
        false
    }

    private fun applyAlphaInPrepareSurfaces(ws: Any, alpha: Float) {
        try {
            val sc = getWindowSurfaceControl(ws) ?: return
            if (!sc.isValid) return
            val tx = wsGetPendingTransaction?.invoke(ws) as? SurfaceControl.Transaction
            if (tx != null) {
                tx.setAlpha(sc, alpha)
            } else {
                applySurfaceAlphaImmediate(sc, alpha)
            }
        } catch (_: Throwable) {
            // ignore
        }
    }

    // ==================== 2. 实时无障碍语义场景查询 ====================

    private data class ParsedNode(
        val nodeId: Long,
        val kind: Int,
        val label: String,
        val bounds: Rect,
        val parentLabel: String,
    )

    private data class ParsedScene(
        val mode: Int,
        val pageIndex: Int,
        val totalPages: Int,
        val openFolderTitle: String,
        val nodes: List<ParsedNode>,
    )

    private fun queryLiveHomeScene(): ParsedScene {
        val empty = ParsedScene(HomeBridgeContract.SCENE_NOT_READY, 0, 0, "", emptyList())
        val ws = findVisibleHomeWindow()
        if (ws == null) {
            moduleRef?.log(Log.INFO, TAG, "HomeBridgeService: queryLiveHomeScene aborted (home WindowState not visible)")
            return empty
        }
        val conn = findHomeAccessibilityConnection(ws)
        if (conn == null) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: queryLiveHomeScene aborted (no a11y connection for com.miui.home)")
            return empty
        }

        val allNodes = fetchNodeTree(conn)
        if (allNodes.isEmpty()) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: queryLiveHomeScene aborted (fetched 0 nodes, rootId=$rootNodeIdValue)")
            return empty
        }

        return try {
            val scene = parseHomeNodeTree(allNodes)
            if (scene.mode == HomeBridgeContract.SCENE_NOT_READY) {
                moduleRef?.log(
                    Log.INFO,
                    TAG,
                    "HomeBridgeService: scene NOT_READY (fetchedNodes=${allNodes.size})",
                )
            }
            scene
        } finally {
            for (node in allNodes.values) {
                try {
                    @Suppress("DEPRECATION")
                    node.recycle()
                } catch (_: Throwable) {
                    // ignore
                }
            }
        }
    }

    private fun fetchNodeTree(connection: Any): LinkedHashMap<Long, AccessibilityNodeInfo> {
        val byId = LinkedHashMap<Long, AccessibilityNodeInfo>(96)
        val visitedQueries = HashSet<Long>(16)
        val queue = ArrayDeque<Long>()
        queue.add(rootNodeIdValue)

        var rounds = 0
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(90L)
        while (queue.isNotEmpty() && rounds < 6 && System.nanoTime() < deadlineNs) {
            val queryId = queue.removeFirst()
            if (!visitedQueries.add(queryId)) continue
            rounds++

            val batch = querySingleNodeBatch(connection, queryId, timeoutMs = if (rounds == 1) 45L else 25L)
            for (info in batch) {
                val id = getSourceNodeId(info)
                if (id != -1L && !byId.containsKey(id)) {
                    byId[id] = info
                } else if (id == -1L) {
                    byId[-(byId.size + 1L)] = info
                }
            }

            // 查找尚未预取到的关键子树（跳过小组件内部深层子节点）
            for (info in byId.values) {
                val resId = info.viewIdResourceName ?: ""
                val cls = info.className?.toString() ?: ""
                if (resId == RES_WIDGET_CONTAINER || cls.contains("AppWidgetHostView")) continue
                val childCount = info.childCount
                for (i in 0 until childCount) {
                    val cid = getChildNodeId(info, i)
                    if (cid != -1L && !byId.containsKey(cid) && !visitedQueries.contains(cid)) {
                        queue.addLast(cid)
                    }
                }
            }
        }
        return byId
    }

    private fun querySingleNodeBatch(
        connection: Any,
        nodeId: Long,
        timeoutMs: Long,
    ): List<AccessibilityNodeInfo> {
        val cbIface = a11yCallbackClass ?: return emptyList()
        val findMethod = connection.javaClass.declaredMethods.firstOrNull {
            it.name == "findAccessibilityNodeInfoByAccessibilityId" && it.parameterTypes.size >= 7
        }?.apply { isAccessible = true } ?: return emptyList()

        val collected = ArrayList<AccessibilityNodeInfo>(64)
        val latch = CountDownLatch(1)
        val hasPrimary = AtomicBoolean(false)

        val rawBinder = object : Binder(CALLBACK_DESCRIPTOR) {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code in 1..6) {
                    try {
                        data.enforceInterface(CALLBACK_DESCRIPTOR)
                    } catch (_: Throwable) {
                        return super.onTransact(code, data, reply, flags)
                    }
                }
                when (code) {
                    1 -> {
                        val info = data.readTypedObject(AccessibilityNodeInfo.CREATOR)
                        data.readInt() // interactionId
                        synchronized(collected) {
                            if (info != null) collected.add(info)
                        }
                        hasPrimary.set(true)
                        return true
                    }
                    2, 3 -> {
                        val list = data.createTypedArrayList(AccessibilityNodeInfo.CREATOR)
                        data.readInt() // interactionId
                        synchronized(collected) {
                            if (list != null) collected.addAll(list)
                        }
                        latch.countDown()
                        return true
                    }
                    else -> return super.onTransact(code, data, reply, flags)
                }
            }
        }

        val callbackProxy = Proxy.newProxyInstance(
            cbIface.classLoader,
            arrayOf(cbIface),
        ) { _, method, _ ->
            if (method.name == "asBinder") rawBinder else null
        }

        val flags = FLAG_PREFETCH_DESCENDANTS_BREADTH_FIRST or FLAG_PREFETCH_UNINTERRUPTIBLE
        val interactionId = interactionIdSeq.incrementAndGet()
        val pid = Process.myPid()
        val tid = Thread.currentThread().id

        try {
            val paramCount = findMethod.parameterTypes.size
            val args = arrayOfNulls<Any?>(paramCount)
            args[0] = nodeId
            args[1] = null // Region
            args[2] = interactionId
            args[3] = callbackProxy
            args[4] = flags
            args[5] = pid
            args[6] = tid
            // 其余可选参数 (MagnificationSpec, float[], Bundle) 保持 null
            findMethod.invoke(connection, *args)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: querySingleNodeBatch failed", t)
        }

        synchronized(collected) {
            return ArrayList(collected)
        }
    }

    private fun parseHomeNodeTree(nodesById: Map<Long, AccessibilityNodeInfo>): ParsedScene {
        // 先检查是否处于原生文件夹展开态（com.miui.home:id/folder_grid_view）
        var folderGridNode: AccessibilityNodeInfo? = null
        var workspaceNode: AccessibilityNodeInfo? = null
        var screenContentNode: AccessibilityNodeInfo? = null
        var hotseatNode: AccessibilityNodeInfo? = null
        var pageIndex = -1
        var totalPages = 0

        for (node in nodesById.values) {
            val resId = node.viewIdResourceName ?: ""
            when (resId) {
                RES_FOLDER_GRID -> folderGridNode = node
                RES_WORKSPACE -> workspaceNode = node
                RES_SCREEN_CONTENT -> screenContentNode = node
                RES_HOTSEAT -> hotseatNode = node
            }
            if (node.className?.toString() == "android.widget.SeekBar") {
                val desc = node.contentDescription?.toString().orEmpty()
                val match = PAGE_DESC_REGEX.find(desc)
                if (match != null) {
                    val cur = match.groupValues[1].toIntOrNull() ?: 1
                    val tot = match.groupValues[2].toIntOrNull() ?: 1
                    if (tot > 0 && cur in 1..tot) {
                        pageIndex = cur - 1
                        totalPages = tot
                    }
                }
            }
        }

        val parsed = ArrayList<ParsedNode>(48)

        // 情况 A：原生文件夹已展开
        if (folderGridNode != null) {
            val gridRect = Rect().also { folderGridNode.getBoundsInScreen(it) }
            // 标题通常位于 folder_grid_view 正上方（同层级兄弟节点，无 resourceId，有 contentDescription）
            var folderTitle = ""
            for (node in nodesById.values) {
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (desc.isEmpty()) continue
                val resId = node.viewIdResourceName.orEmpty()
                if (resId.isNotEmpty()) continue
                val r = Rect().also { node.getBoundsInScreen(it) }
                if (r.bottom <= gridRect.top + 30 && r.bottom >= gridRect.top - 420 && r.width() > 200) {
                    folderTitle = desc
                    break
                }
            }

            collectSubtreeNodes(folderGridNode, nodesById) { child ->
                if (child.viewIdResourceName == RES_ICON) {
                    val label = child.contentDescription?.toString()?.trim().orEmpty()
                    val r = Rect().also { child.getBoundsInScreen(it) }
                    if (label.isNotEmpty() && r.width() > 20 && r.height() > 20) {
                        parsed.add(
                            ParsedNode(
                                nodeId = getSourceNodeId(child),
                                kind = HomeBridgeContract.NODE_OPEN_FOLDER_APP,
                                label = label,
                                bounds = r,
                                parentLabel = folderTitle,
                            ),
                        )
                    }
                }
            }
            return if (parsed.isNotEmpty()) {
                ParsedScene(
                    mode = HomeBridgeContract.SCENE_OPEN_FOLDER,
                    pageIndex = pageIndex.coerceAtLeast(0),
                    totalPages = totalPages,
                    openFolderTitle = folderTitle,
                    nodes = parsed,
                )
            } else {
                ParsedScene(HomeBridgeContract.SCENE_NOT_READY, 0, 0, "", emptyList())
            }
        }

        // 情况 B：普通主屏工作区态
        if (workspaceNode == null || screenContentNode == null) {
            return ParsedScene(HomeBridgeContract.SCENE_NOT_READY, 0, 0, "", emptyList())
        }

        val hotseatChildIds = HashSet<Long>()
        if (hotseatNode != null) {
            collectSubtreeNodes(hotseatNode, nodesById) { child ->
                val cid = getSourceNodeId(child)
                if (cid != -1L) hotseatChildIds.add(cid)
                val resId = child.viewIdResourceName ?: ""
                val label = child.contentDescription?.toString()?.trim().orEmpty()
                val r = Rect().also { child.getBoundsInScreen(it) }
                if (r.width() <= 20 || r.height() <= 20) return@collectSubtreeNodes
                when (resId) {
                    RES_ICON -> if (label.isNotEmpty()) {
                        parsed.add(
                            ParsedNode(
                                nodeId = cid,
                                kind = HomeBridgeContract.NODE_DOCK_APP,
                                label = label,
                                bounds = r,
                                parentLabel = "",
                            ),
                        )
                    }
                    RES_FOLDER -> {
                        parsed.add(
                            ParsedNode(
                                nodeId = cid,
                                kind = HomeBridgeContract.NODE_DOCK_FOLDER,
                                label = label,
                                bounds = r,
                                parentLabel = "",
                            ),
                        )
                    }
                }
            }
        }

        collectSubtreeNodes(screenContentNode, nodesById) { child ->
            val cid = getSourceNodeId(child)
            if (cid in hotseatChildIds) return@collectSubtreeNodes
            val resId = child.viewIdResourceName ?: ""
            val label = child.contentDescription?.toString()?.trim().orEmpty()
            val r = Rect().also { child.getBoundsInScreen(it) }
            if (r.width() <= 20 || r.height() <= 20) return@collectSubtreeNodes

            when (resId) {
                RES_ICON -> if (label.isNotEmpty()) {
                    parsed.add(
                        ParsedNode(
                            nodeId = cid,
                            kind = HomeBridgeContract.NODE_APP,
                            label = label,
                            bounds = r,
                            parentLabel = "",
                        ),
                    )
                }

                RES_FOLDER -> {
                    // 收集文件夹直接子项（大文件夹会暴露带 contentDescription 的直达子 App 节点）
                    val directChildren = ArrayList<ParsedNode>()
                    val count = child.childCount
                    for (i in 0 until count) {
                        val subId = getChildNodeId(child, i)
                        val sub = nodesById[subId] ?: continue
                        val subLabel = sub.contentDescription?.toString()?.trim().orEmpty()
                        val subRect = Rect().also { sub.getBoundsInScreen(it) }
                        if (subLabel.isNotEmpty() && subRect.width() > 30 && subRect.height() > 30) {
                            directChildren.add(
                                ParsedNode(
                                    nodeId = subId,
                                    kind = HomeBridgeContract.NODE_BIG_FOLDER_CHILD,
                                    label = subLabel,
                                    bounds = subRect,
                                    parentLabel = label,
                                ),
                            )
                        }
                    }

                    val isBigFolder = directChildren.isNotEmpty() || r.width() > r.height() * 1.35f || r.width() > 420
                    parsed.add(
                        ParsedNode(
                            nodeId = cid,
                            kind = if (isBigFolder) {
                                HomeBridgeContract.NODE_BIG_FOLDER
                            } else {
                                HomeBridgeContract.NODE_SMALL_FOLDER
                            },
                            label = label,
                            bounds = r,
                            parentLabel = "",
                        ),
                    )
                    parsed.addAll(directChildren)
                }
            }
        }

        return ParsedScene(
            mode = HomeBridgeContract.SCENE_WORKSPACE,
            pageIndex = pageIndex.coerceAtLeast(0),
            totalPages = totalPages,
            openFolderTitle = "",
            nodes = parsed,
        )
    }

    private fun collectSubtreeNodes(
        root: AccessibilityNodeInfo,
        nodesById: Map<Long, AccessibilityNodeInfo>,
        visitor: (AccessibilityNodeInfo) -> Unit,
    ) {
        val visited = HashSet<Long>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeFirst()
            val id = getSourceNodeId(current)
            if (id != -1L && !visited.add(id)) continue
            val resId = current.viewIdResourceName ?: ""
            if (resId == RES_WIDGET_CONTAINER) continue
            visitor(current)
            val count = current.childCount
            for (i in 0 until count) {
                val cid = getChildNodeId(current, i)
                val child = nodesById[cid] ?: continue
                stack.addLast(child)
            }
        }
    }

    // ==================== 3. 原生节点点击（展开文件夹） ====================

    private fun performHomeNodeClick(nodeId: Long): Boolean {
        if (nodeId == -1L) return false
        val ws = findVisibleHomeWindow() ?: return false
        val conn = findHomeAccessibilityConnection(ws) ?: return false
        val cbIface = a11yCallbackClass ?: return false
        val performMethod = conn.javaClass.declaredMethods.firstOrNull {
            it.name == "performAccessibilityAction" && it.parameterTypes.size >= 8
        }?.apply { isAccessible = true } ?: return false

        val latch = CountDownLatch(1)
        val okRef = AtomicBoolean(false)
        val rawBinder = object : Binder(CALLBACK_DESCRIPTOR) {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == 4) {
                    try {
                        data.enforceInterface(CALLBACK_DESCRIPTOR)
                        okRef.set(data.readBoolean())
                        data.readInt()
                    } catch (_: Throwable) {
                        // ignore
                    } finally {
                        latch.countDown()
                    }
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }
        val callbackProxy = Proxy.newProxyInstance(
            cbIface.classLoader,
            arrayOf(cbIface),
        ) { _, method, _ ->
            if (method.name == "asBinder") rawBinder else null
        }

        return try {
            performMethod.invoke(
                conn,
                nodeId,
                AccessibilityNodeInfo.ACTION_CLICK,
                null as Bundle?,
                interactionIdSeq.incrementAndGet(),
                callbackProxy,
                0,
                Process.myPid(),
                Thread.currentThread().id,
            )
            latch.await(60L, TimeUnit.MILLISECONDS)
            okRef.get()
        } catch (t: Throwable) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: performHomeNodeClick failed", t)
            false
        }
    }

    // ==================== 辅助方法 ====================

    private fun writeSceneToParcel(scene: ParsedScene, reply: Parcel?) {
        if (reply == null) return
        reply.writeInt(scene.mode)
        reply.writeInt(scene.pageIndex)
        reply.writeInt(scene.totalPages)
        reply.writeString(scene.openFolderTitle)
        reply.writeInt(scene.nodes.size)
        for (n in scene.nodes) {
            reply.writeLong(n.nodeId)
            reply.writeInt(n.kind)
            reply.writeString(n.label)
            reply.writeInt(n.bounds.left)
            reply.writeInt(n.bounds.top)
            reply.writeInt(n.bounds.right)
            reply.writeInt(n.bounds.bottom)
            reply.writeString(n.parentLabel)
        }
    }

    private fun findVisibleHomeWindow(): Any? {
        val wms = wmsInstance ?: return null
        val root = ScReflect.fieldValue(wms, "mRoot") ?: return null
        val getDisplayContent = root.javaClass.findMethodOrNull(
            "getDisplayContent",
            arrayOf(Int::class.javaPrimitiveType!!),
        ) ?: return null
        val dc = try {
            getDisplayContent.invoke(root, Display.DEFAULT_DISPLAY)
        } catch (_: Throwable) {
            null
        } ?: return null

        val forAllWindows = dc.javaClass.findMethodOrNull(
            "forAllWindows",
            arrayOf(Consumer::class.java, Boolean::class.javaPrimitiveType!!),
        ) ?: return null

        var found: Any? = null
        val consumer = Consumer<Any> { ws ->
            if (found != null) return@Consumer
            val pkg = try {
                wsGetOwningPackage?.invoke(ws) as? String
            } catch (_: Throwable) {
                null
            }
            if (pkg != HyperDuskKeys.PKG_HOME) return@Consumer
            val attrs = ScReflect.fieldValue(ws, "mAttrs") as? WindowManager.LayoutParams ?: return@Consumer
            if (attrs.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION) return@Consumer
            val visible = try {
                (wsIsVisible?.invoke(ws) as? Boolean) == true
            } catch (_: Throwable) {
                true
            }
            if (visible) {
                found = ws
            }
        }
        val globalLock = ScReflect.fieldValue(wms, "mGlobalLock")
        try {
            if (globalLock != null) {
                synchronized(globalLock) {
                    forAllWindows.invoke(dc, consumer, true)
                }
            } else {
                forAllWindows.invoke(dc, consumer, true)
            }
        } catch (_: Throwable) {
            // ignore
        }
        return found
    }

    private fun findHomeAccessibilityConnection(ws: Any): Any? {
        val awm = resolveA11yWindowManager() ?: return null
        val client = ScReflect.fieldValue(ws, "mClient")
        val windowToken = try {
            client?.javaClass?.findMethodOrNull("asBinder")?.invoke(client) as? IBinder
        } catch (_: Throwable) {
            null
        }

        // 方式 1：通过 WindowState.mClient.asBinder() 精确查 windowId
        if (windowToken != null) {
            try {
                val findWinId = awm.javaClass.findMethodOrNull(
                    "findWindowIdLocked",
                    arrayOf(Int::class.javaPrimitiveType!!, IBinder::class.java),
                )
                val getConn = awm.javaClass.findMethodOrNull(
                    "getConnectionLocked",
                    arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
                )
                if (findWinId != null && getConn != null) {
                    val winId = (findWinId.invoke(awm, 0, windowToken) as? Int) ?: -1
                    if (winId != -1) {
                        val wrapper = getConn.invoke(awm, 0, winId)
                        val remote = wrapper?.javaClass?.findMethodOrNull("getRemote")?.invoke(wrapper)
                        if (remote != null) return remote
                    }
                }
            } catch (_: Throwable) {
                // fall through to map scan
            }
        }

        // 方式 2：兜底遍历 mInteractionConnections[user=0] 中 packageName == com.miui.home 的连接
        return try {
            @Suppress("UNCHECKED_CAST")
            val userMap = ScReflect.fieldValue(awm, "mInteractionConnections") as? SparseArray<SparseArray<Any>>
            val userConns = userMap?.get(0) ?: return null
            for (i in userConns.size() - 1 downTo 0) {
                val wrapper = userConns.valueAt(i) ?: continue
                val pkg = ScReflect.fieldValue(wrapper, "mPackageName") as? String
                if (pkg == HyperDuskKeys.PKG_HOME) {
                    val remote = ScReflect.fieldValue(wrapper, "mConnection")
                    if (remote != null) return remote
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveA11yWindowManager(): Any? {
        a11yWindowManager?.let { return it }
        val ams = amsInstance ?: return null
        val awm = ScReflect.fieldValue(ams, "mA11yWindowManager")
        if (awm != null) a11yWindowManager = awm
        return awm
    }

    private fun getWindowSurfaceControl(ws: Any): SurfaceControl? = try {
        (wsGetSurfaceControl?.invoke(ws) as? SurfaceControl)
            ?: (ScReflect.fieldValue(ws, "mSurfaceControl") as? SurfaceControl)
    } catch (_: Throwable) {
        null
    }

    private fun getSourceNodeId(info: AccessibilityNodeInfo): Long = try {
        (nodeGetSourceNodeId?.invoke(info) as? Long) ?: -1L
    } catch (_: Throwable) {
        -1L
    }

    private fun getChildNodeId(info: AccessibilityNodeInfo, index: Int): Long = try {
        (nodeGetChildId?.invoke(info, index) as? Long) ?: -1L
    } catch (_: Throwable) {
        -1L
    }

    private fun isAuthorizedCaller(uid: Int): Boolean {
        if (uid == Process.SYSTEM_UID || uid == 0) return true
        val sysUiUid = resolvePackageUid(PKG_SYSTEMUI) { cachedSystemUiUid = it }
        return sysUiUid > 0 && uid == sysUiUid
    }

    private fun isHomeCallerUid(uid: Int): Boolean {
        val homeUid = resolvePackageUid(HyperDuskKeys.PKG_HOME) { cachedHomeUid = it }
        return homeUid > 0 && uid == homeUid
    }

    private fun resolvePackageUid(pkg: String, cacheSetter: (Int) -> Unit): Int {
        val cached = if (pkg == PKG_SYSTEMUI) cachedSystemUiUid else cachedHomeUid
        if (cached > 0) return cached
        val ctx = systemContext ?: (ScReflect.fieldValue(wmsInstance, "mContext") as? Context) ?: return -1
        return try {
            val uid = ctx.packageManager.getApplicationInfo(pkg, 0).uid
            cacheSetter(uid)
            uid
        } catch (_: Throwable) {
            -1
        }
    }

    private fun isIconPullDownEnabled(): Boolean = try {
        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_ICON_PULLDOWN)
    } catch (_: Throwable) {
        false
    }
}
