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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * `system_server` 侧桌面实时语义查询与 `SurfaceControl` 隐身桥接服务。
 *
 * 能力与安全边界：
 *  1. 复用 `WindowManagerService#onTransact` 私有事务码 [HomeBridgeContract.TRANSACTION_BRIDGE]，
 *     严格限制仅允许 `com.android.systemui` 或 `Process.SYSTEM_UID` 调用；
 *  2. 复用 `AccessibilityManagerService` 内置的官方 `InteractionBridge` + `AccessibilityInteractionClient`
 *     （启用节点缓存后单次 ~4ms IPC 预取整棵语义树），实时读取 `com.miui.home` 当前页码、
 *     原生文件夹展开态及每个可见图标的 1px 屏幕坐标，零手写回调、零手动切页；
 *  3. 通过 `SurfaceControl.Transaction` 仅调整 `com.miui.home` 窗口透明度而保留底层实时壁纸，
 *     并内置三重强制恢复兜底：`IBinder.DeathRecipient` + 12s 看门狗 + 窗口失焦/重排保护。
 */
internal object HomeBridgeService {

    private const val TAG = HyperDuskKeys.TAG
    private const val PKG_SYSTEMUI = "com.android.systemui"
    private const val CLASS_WMS = "com.android.server.wm.WindowManagerService"
    private const val CLASS_WINDOW_STATE = "com.android.server.wm.WindowState"
    private const val CLASS_AMS = "com.android.server.accessibility.AccessibilityManagerService"
    private const val CLASS_AIC = "android.view.accessibility.AccessibilityInteractionClient"

    private const val RES_WORKSPACE = "com.miui.home:id/workspace"
    private const val RES_SCREEN_CONTENT = "com.miui.home:id/screen_content"
    private const val RES_HOTSEAT = "com.miui.home:id/hotseat"
    private const val RES_ICON = "com.miui.home:id/icon_icon"
    private const val RES_FOLDER = "com.miui.home:id/folder"
    private const val RES_FOLDER_GRID = "com.miui.home:id/folder_grid_view"
    private const val RES_WIDGET_CONTAINER = "com.miui.home:id/widget_container"

    private const val STATE_FLAG_ACCESSIBILITY_ENABLED = 0x1
    private const val FLAG_PREFETCH_DESCENDANTS_HYBRID = 16
    private const val ACTIVE_WINDOW_ID = Int.MAX_VALUE
    private const val MAX_TRAVERSE_NODES = 256
    private const val SAFETY_RESTORE_TIMEOUT_MS = 12_000L

    private val PAGE_DESC_REGEX = Regex("""(\d+)\D+(\d+)""")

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

    @Volatile
    private var bridgeCacheInitialized = false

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
    private var amsGetInteractionBridge: Method? = null

    @Volatile
    private var aicClass: Class<*>? = null

    @Volatile
    private var aicGetInstance: Method? = null

    @Volatile
    private var aicGetCache: Method? = null

    @Volatile
    private var aicGetConnection: Method? = null

    @Volatile
    private var aicAddConnection: Method? = null

    @Volatile
    private var aicClearCache: Method? = null

    @Volatile
    private var aicFindById: Method? = null

    @Volatile
    private var aicPerformAction: Method? = null

    @Volatile
    private var nodeGetSourceNodeId: Method? = null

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
        val aic = classLoader.findClassOrNull(CLASS_AIC)
        aicClass = aic
        if (aic != null) {
            aicGetInstance = aic.findMethodOrNull("getInstance", arrayOf(Context::class.java))
            aicGetCache = aic.findMethodOrNull("getCache", arrayOf(Int::class.javaPrimitiveType!!))
            aicGetConnection = aic.findMethodOrNull("getConnection", arrayOf(Int::class.javaPrimitiveType!!))
            aicAddConnection = aic.declaredMethods.firstOrNull {
                it.name == "addConnection" && it.parameterTypes.size == 3
            }?.apply { isAccessible = true }
            aicClearCache = aic.findMethodOrNull("clearCache", arrayOf(Int::class.javaPrimitiveType!!))
            aicFindById = aic.findMethodOrNull(
                "findAccessibilityNodeInfoByAccessibilityId",
                arrayOf(
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Long::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Bundle::class.java,
                ),
            )
            aicPerformAction = aic.findMethodOrNull(
                "performAccessibilityAction",
                arrayOf(
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Long::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Bundle::class.java,
                ),
            )
        }
        nodeGetSourceNodeId = AccessibilityNodeInfo::class.java.findMethodOrNull("getSourceNodeId")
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
        amsGetInteractionBridge = amsCls.findMethodOrNull("getInteractionBridge")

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
                        "HomeBridgeService captured AMS (awm=${a11yWindowManager != null}, " +
                            "bridgeMethod=${amsGetInteractionBridge != null}, aicFind=${aicFindById != null})",
                    )
                }
                res
            }
        }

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
                    reply?.writeInt(if (resolveA11yWindowManager() != null && amsGetInteractionBridge != null) 1 else 0)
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

    fun onLauncherLeftForeground(reason: String) {
        if (targetHomeAlpha < 0.999f) {
            restoreHomeAlphaSafe(reason)
        }
    }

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

    // ==================== 2. 官方 InteractionBridge 实时场景查询 ====================

    private data class BridgeSession(
        val client: Any,
        val connectionId: Int,
        val windowId: Int,
    )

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

    private fun openBridgeSession(): BridgeSession? {
        val ams = amsInstance ?: return null
        val getBridge = amsGetInteractionBridge ?: return null
        val getClient = aicGetInstance ?: return null
        val ctx = systemContext ?: (ScReflect.fieldValue(ams, "mContext") as? Context)
            ?: (ScReflect.fieldValue(wmsInstance, "mContext") as? Context)
            ?: return null

        val bridge = try {
            getBridge.invoke(ams)
        } catch (t: Throwable) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: getInteractionBridge failed", t)
            return null
        } ?: return null

        val connectionId = (ScReflect.fieldValue(bridge, "mConnectionId") as? Int) ?: -1
        if (connectionId == -1) return null

        ensureCacheEnabledForConnection(connectionId)

        val client = try {
            getClient.invoke(null, ctx)
        } catch (t: Throwable) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: AIC.getInstance failed", t)
            return null
        } ?: return null

        val ws = findVisibleHomeWindow()
        val windowId = if (ws != null) resolveHomeWindowId(ws) else -1
        return BridgeSession(
            client = client,
            connectionId = connectionId,
            windowId = if (windowId != -1) windowId else ACTIVE_WINDOW_ID,
        )
    }

    private fun ensureCacheEnabledForConnection(connectionId: Int) {
        if (bridgeCacheInitialized) return
        try {
            val existingCache = aicGetCache?.invoke(null, connectionId)
            if (existingCache == null) {
                val serviceConn = aicGetConnection?.invoke(null, connectionId)
                if (serviceConn != null && aicAddConnection != null) {
                    aicAddConnection?.invoke(null, connectionId, serviceConn, true)
                }
            }
            bridgeCacheInitialized = true
        } catch (t: Throwable) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: enable AIC cache failed", t)
        }
    }

    private fun queryLiveHomeScene(): ParsedScene {
        val empty = ParsedScene(HomeBridgeContract.SCENE_NOT_READY, 0, 0, "", emptyList())
        val session = openBridgeSession()
        if (session == null) {
            moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: openBridgeSession returned null")
            return empty
        }
        val findById = aicFindById ?: return empty

        try {
            aicClearCache?.invoke(session.client, session.connectionId)
        } catch (_: Throwable) {
            // ignore
        }

        var root = queryRootNode(findById, session.client, session.connectionId, session.windowId)
        if (root == null && session.windowId != ACTIVE_WINDOW_ID) {
            root = queryRootNode(findById, session.client, session.connectionId, ACTIVE_WINDOW_ID)
        }
        if (root == null) {
            moduleRef?.log(
                Log.WARN,
                TAG,
                "HomeBridgeService: AIC root is null (connId=${session.connectionId}, winId=${session.windowId})",
            )
            return empty
        }

        val rootPkg = root.packageName?.toString().orEmpty()
        if (rootPkg != HyperDuskKeys.PKG_HOME) {
            moduleRef?.log(Log.INFO, TAG, "HomeBridgeService: root pkg='$rootPkg' != com.miui.home, skipping")
            recycleQuietly(root)
            return empty
        }

        // 遍历整棵语义树（跳过小组件内部深层子节点，命中缓存后仅需数毫秒）
        val allNodes = ArrayList<AccessibilityNodeInfo>(96)
        val childrenMap = HashMap<AccessibilityNodeInfo, List<AccessibilityNodeInfo>>(96)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        allNodes.add(root)

        while (queue.isNotEmpty() && allNodes.size < MAX_TRAVERSE_NODES) {
            val current = queue.removeFirst()
            val resId = current.viewIdResourceName.orEmpty()
            val cls = current.className?.toString().orEmpty()
            if (resId == RES_WIDGET_CONTAINER || cls.contains("AppWidgetHostView")) {
                continue
            }
            val count = current.childCount
            if (count <= 0) continue
            val children = ArrayList<AccessibilityNodeInfo>(count)
            for (i in 0 until count) {
                if (allNodes.size >= MAX_TRAVERSE_NODES) break
                val child = try {
                    current.getChild(i)
                } catch (_: Throwable) {
                    null
                } ?: continue
                children.add(child)
                allNodes.add(child)
                queue.addLast(child)
            }
            childrenMap[current] = children
        }

        return try {
            val scene = parseLiveTree(allNodes, childrenMap)
            if (scene.mode == HomeBridgeContract.SCENE_NOT_READY) {
                moduleRef?.log(
                    Log.INFO,
                    TAG,
                    "HomeBridgeService: scene NOT_READY (traversedNodes=${allNodes.size})",
                )
            }
            scene
        } finally {
            for (n in allNodes) {
                recycleQuietly(n)
            }
        }
    }

    private fun queryRootNode(
        findById: Method,
        client: Any,
        connectionId: Int,
        windowId: Int,
    ): AccessibilityNodeInfo? = try {
        findById.invoke(
            client,
            connectionId,
            windowId,
            rootNodeIdValue,
            false,
            FLAG_PREFETCH_DESCENDANTS_HYBRID,
            null as Bundle?,
        ) as? AccessibilityNodeInfo
    } catch (t: Throwable) {
        moduleRef?.log(Log.WARN, TAG, "HomeBridgeService: AIC.findById failed (winId=$windowId)", t)
        null
    }

    private fun parseLiveTree(
        allNodes: List<AccessibilityNodeInfo>,
        childrenMap: Map<AccessibilityNodeInfo, List<AccessibilityNodeInfo>>,
    ): ParsedScene {
        var folderGridNode: AccessibilityNodeInfo? = null
        var workspaceNode: AccessibilityNodeInfo? = null
        var screenContentNode: AccessibilityNodeInfo? = null
        var hotseatNode: AccessibilityNodeInfo? = null
        var pageIndex = -1
        var totalPages = 0

        for (node in allNodes) {
            when (node.viewIdResourceName.orEmpty()) {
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
            var folderTitle = ""
            for (node in allNodes) {
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (desc.isEmpty() || !node.viewIdResourceName.isNullOrEmpty()) continue
                val r = Rect().also { node.getBoundsInScreen(it) }
                if (r.bottom <= gridRect.top + 30 && r.bottom >= gridRect.top - 420 && r.width() > 200) {
                    folderTitle = desc
                    break
                }
            }

            walkSubtree(folderGridNode, childrenMap) { child ->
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

        val hotseatNodes = HashSet<AccessibilityNodeInfo>()
        if (hotseatNode != null) {
            walkSubtree(hotseatNode, childrenMap) { child ->
                hotseatNodes.add(child)
                val resId = child.viewIdResourceName.orEmpty()
                val label = child.contentDescription?.toString()?.trim().orEmpty()
                val r = Rect().also { child.getBoundsInScreen(it) }
                if (r.width() <= 20 || r.height() <= 20) return@walkSubtree
                when (resId) {
                    RES_ICON -> if (label.isNotEmpty()) {
                        parsed.add(
                            ParsedNode(
                                nodeId = getSourceNodeId(child),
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
                                nodeId = getSourceNodeId(child),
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

        walkSubtree(screenContentNode, childrenMap) { child ->
            if (child in hotseatNodes) return@walkSubtree
            val resId = child.viewIdResourceName.orEmpty()
            val label = child.contentDescription?.toString()?.trim().orEmpty()
            val r = Rect().also { child.getBoundsInScreen(it) }
            if (r.width() <= 20 || r.height() <= 20) return@walkSubtree

            when (resId) {
                RES_ICON -> if (label.isNotEmpty()) {
                    parsed.add(
                        ParsedNode(
                            nodeId = getSourceNodeId(child),
                            kind = HomeBridgeContract.NODE_APP,
                            label = label,
                            bounds = r,
                            parentLabel = "",
                        ),
                    )
                }

                RES_FOLDER -> {
                    val directChildren = ArrayList<ParsedNode>()
                    val subList = childrenMap[child].orEmpty()
                    for (sub in subList) {
                        val subLabel = sub.contentDescription?.toString()?.trim().orEmpty()
                        val subRect = Rect().also { sub.getBoundsInScreen(it) }
                        if (subLabel.isNotEmpty() && subRect.width() > 30 && subRect.height() > 30) {
                            directChildren.add(
                                ParsedNode(
                                    nodeId = getSourceNodeId(sub),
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
                            nodeId = getSourceNodeId(child),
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

    private fun walkSubtree(
        root: AccessibilityNodeInfo,
        childrenMap: Map<AccessibilityNodeInfo, List<AccessibilityNodeInfo>>,
        visitor: (AccessibilityNodeInfo) -> Unit,
    ) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeFirst()
            if (current.viewIdResourceName == RES_WIDGET_CONTAINER) continue
            visitor(current)
            val children = childrenMap[current] ?: continue
            for (c in children) {
                stack.addLast(c)
            }
        }
    }

    // ==================== 3. 原生节点点击（展开文件夹） ====================

    private fun performHomeNodeClick(nodeId: Long): Boolean {
        if (nodeId == -1L) return false
        val session = openBridgeSession() ?: return false
        val performAction = aicPerformAction ?: return false
        return try {
            val ok = (performAction.invoke(
                session.client,
                session.connectionId,
                session.windowId,
                nodeId,
                AccessibilityNodeInfo.ACTION_CLICK,
                null as Bundle?,
            ) as? Boolean) == true
            if (!ok && session.windowId != ACTIVE_WINDOW_ID) {
                (performAction.invoke(
                    session.client,
                    session.connectionId,
                    ACTIVE_WINDOW_ID,
                    nodeId,
                    AccessibilityNodeInfo.ACTION_CLICK,
                    null as Bundle?,
                ) as? Boolean) == true
            } else {
                ok
            }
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

    private fun resolveHomeWindowId(ws: Any): Int {
        val awm = resolveA11yWindowManager() ?: return -1
        val client = ScReflect.fieldValue(ws, "mClient")
        val windowToken = try {
            client?.javaClass?.findMethodOrNull("asBinder")?.invoke(client) as? IBinder
        } catch (_: Throwable) {
            null
        }
        if (windowToken != null) {
            try {
                val findWinId = awm.javaClass.findMethodOrNull(
                    "findWindowIdLocked",
                    arrayOf(Int::class.javaPrimitiveType!!, IBinder::class.java),
                )
                val winId = (findWinId?.invoke(awm, 0, windowToken) as? Int) ?: -1
                if (winId != -1) return winId
            } catch (_: Throwable) {
                // fall through
            }
        }
        return try {
            @Suppress("UNCHECKED_CAST")
            val userMap = ScReflect.fieldValue(awm, "mInteractionConnections") as? SparseArray<SparseArray<Any>>
            val userConns = userMap?.get(0) ?: return -1
            for (i in userConns.size() - 1 downTo 0) {
                val wrapper = userConns.valueAt(i) ?: continue
                val pkg = ScReflect.fieldValue(wrapper, "mPackageName") as? String
                if (pkg == HyperDuskKeys.PKG_HOME) {
                    return userConns.keyAt(i)
                }
            }
            -1
        } catch (_: Throwable) {
            -1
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

    private fun recycleQuietly(info: AccessibilityNodeInfo) {
        try {
            @Suppress("DEPRECATION")
            info.recycle()
        } catch (_: Throwable) {
            // ignore
        }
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
