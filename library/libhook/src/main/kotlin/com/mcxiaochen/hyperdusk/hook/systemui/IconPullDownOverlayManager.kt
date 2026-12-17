package com.mcxiaochen.hyperdusk.hook.systemui

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import com.mcxiaochen.hyperdusk.config.HomeBridgeContract
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import io.github.libxposed.api.XposedModule
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

/**
 * `SystemUI` 侧图标下沉舞台生命周期管理器（ColorOS 14 流式交互 + HyperOS 4 美学）。
 *
 * 协同 [SystemServerHomeBridge]、[LauncherLayoutRepository] 与 [IconPullDownStageView]：
 *  1. 切屏瞬间防旧页：结合桌面横向翻页追踪与动态学习网格，在 `SemanticsPauseManager` 未恢复时自动纠偏新页；
 *  2. 1:1 跟手回退：支持在触发侧边缘带或聚拢区下方实时向下回拖，中途可随时打断重聚，松手按真实速度弹簧放回；
 *  3. 4 秒轻量心跳：按住思考任意时长均不会触发 12 秒看门狗误还原，同时保留进程崩溃/失焦兜底；
 *  4. 跨图层柔和融合：将舞台着陆区间的连续透明度平滑同步至 `com.miui.home` `SurfaceControl`，彻底消除回弹割裂感。
 */
internal class IconPullDownOverlayManager(
    private val module: XposedModule,
    private val context: Context,
    private val repository: LauncherLayoutRepository,
    private val homeBridge: SystemServerHomeBridge,
    private val wallpaperBlurEngine: WallpaperBlurEngine,
) : IconPullDownInputController.OverlaySink {

    private data class LearnedDesktopGrid(
        val gridLeft: Float,
        val gridTop: Float,
        val cellW: Float,
        val cellH: Float,
    )

    private val windowManager: WindowManager? =
        context.getSystemService(WindowManager::class.java)
    private val vibrator: Vibrator? =
        context.getSystemService(Vibrator::class.java)
    private val launcherApps: LauncherApps? =
        context.getSystemService(LauncherApps::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val swipeSnapshotExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hyperdusk-swipe-base").apply { isDaemon = true }
    }
    private val glassShader = HyperOs4LiquidGlassShader(module)

    private var stageView: IconPullDownStageView? = null
    private var attached: Boolean = false
    private var lastAppliedLauncherAlpha: Float = 1f

    // ---- 切屏防旧页状态（含翻页基准页快照，彻底消除动画未结束即触发旧页） ----
    private var lastConfirmedPageIndex: Int = -1

    @Volatile
    private var swipeBasePageIndex: Int = -1
    private var swipeEpochMs: Long = 0L
    private var lastHorizontalSwipeMs: Long = 0L
    private var pendingSwipeDelta: Int = 0
    private var learnedGrid: LearnedDesktopGrid? = null

    // ---- 1:1 跟手回退状态（严格区分聚拢阵内选点与死区外回退） ----
    private var activeSide: EdgePullDownStateMachine.Side = EdgePullDownStateMachine.Side.RIGHT
    private var gestureDownY: Float = 0f
    private var outerGutterPeakY: Float = Float.NaN
    private var belowZoneEnterY: Float = Float.NaN
    private var pullbackAnchorY: Float = 0f
    private var inPullback: Boolean = false
    private var activeClusterBounds: RectF = RectF()

    // ---- 4 秒看门狗心跳 ----
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!attached || lastAppliedLauncherAlpha >= 0.999f) return
            homeBridge.setLauncherAlpha(lastAppliedLauncherAlpha)
            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
        }
    }

    override fun onHomeHorizontalSwipe(deltaPage: Int, uptimeMs: Long) {
        if (uptimeMs - lastHorizontalSwipeMs <= SWIPE_ACCUMULATE_WINDOW_MS) {
            pendingSwipeDelta += deltaPage
        } else {
            pendingSwipeDelta = deltaPage
            swipeEpochMs = uptimeMs
            if (lastConfirmedPageIndex >= 0) {
                swipeBasePageIndex = lastConfirmedPageIndex
            } else {
                // 首次/切回桌面后首次翻页：抬手 0ms 瞬间异步快照翻页前语义页码（~4ms，不阻塞主线程）
                swipeBasePageIndex = -1
                val epoch = uptimeMs
                swipeSnapshotExecutor.execute {
                    val scene = homeBridge.queryLiveScene()
                    if (scene.bridgeAvailable &&
                        scene.mode == HomeBridgeContract.SCENE_WORKSPACE &&
                        swipeEpochMs == epoch &&
                        swipeBasePageIndex < 0
                    ) {
                        swipeBasePageIndex = scene.pageIndex
                    }
                }
            }
        }
        lastHorizontalSwipeMs = uptimeMs
    }

    override fun onActivated(
        side: EdgePullDownStateMachine.Side,
        downX: Float,
        downY: Float,
        x: Float,
        y: Float,
    ): Boolean {
        val snapshot = repository.getFreshSnapshotSync()
        if (snapshot.pages.isEmpty()) {
            module.log(Log.WARN, TAG, "icon_pulldown: skipped, launcher snapshot empty")
            return false
        }

        val liveScene = homeBridge.queryLiveScene()
        if (!liveScene.bridgeAvailable) {
            module.log(
                Log.WARN,
                TAG,
                "icon_pulldown: system_server HomeBridge unavailable (reboot required after system_server update)",
            )
            return false
        }
        if (liveScene.mode == HomeBridgeContract.SCENE_NOT_READY) {
            module.log(Log.INFO, TAG, "icon_pulldown: skipped, launcher scene not ready (edit/minus1/drawer)")
            return false
        }

        val (screenW, screenH) = readFullScreenSize()
        val density = context.resources.displayMetrics.density
        val includeDock = readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_INCLUDE_DOCK, false)
        val showBubble = readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_LABEL_BUBBLE, true)

        val nowMs = SystemClock.uptimeMillis()
        var effectivePageIndex = liveScene.pageIndex
        var useLiveWorkspaceNodes = true

        if (liveScene.mode == HomeBridgeContract.SCENE_WORKSPACE) {
            // 检测翻页动画未结束 / SemanticsPauseManager 延迟导致的旧页残留
            val dtSinceSwipe = nowMs - lastHorizontalSwipeMs
            val recentSwipe = dtSinceSwipe <= STALE_PAGE_WINDOW_MS && pendingSwipeDelta != 0
            val basePage = if (swipeBasePageIndex >= 0) swipeBasePageIndex else lastConfirmedPageIndex
            val isStaleKnownBase = recentSwipe && basePage >= 0 && liveScene.pageIndex == basePage
            val isStaleFirstSwipe = recentSwipe && basePage < 0 && dtSinceSwipe <= FIRST_SWIPE_BLIND_WINDOW_MS
            if (isStaleKnownBase || isStaleFirstSwipe) {
                val originPage = if (basePage >= 0) basePage else liveScene.pageIndex
                val predicted = (originPage + pendingSwipeDelta)
                    .coerceIn(0, (snapshot.pages.size - 1).coerceAtLeast(0))
                if (predicted != liveScene.pageIndex) {
                    effectivePageIndex = predicted
                    useLiveWorkspaceNodes = false
                    module.log(
                        Log.INFO,
                        TAG,
                        "icon_pulldown: corrected stale semantics page ${liveScene.pageIndex + 1} -> ${predicted + 1} " +
                            "(base=${basePage + 1}, swipeDelta=$pendingSwipeDelta, dt=${dtSinceSwipe}ms)",
                    )
                }
            } else {
                // 正常新鲜场景，顺手学习真实 1px 桌面网格几何
                updateLearnedGridFromLiveScene(liveScene, snapshot.pages.getOrNull(liveScene.pageIndex))
            }
            lastConfirmedPageIndex = effectivePageIndex
            swipeBasePageIndex = -1
            pendingSwipeDelta = 0
        }

        val stagePlan = when (liveScene.mode) {
            HomeBridgeContract.SCENE_OPEN_FOLDER -> buildOpenFolderPlan(
                side = side,
                liveScene = liveScene,
                snapshot = snapshot,
                screenW = screenW,
                screenH = screenH,
                density = density,
                showBubble = showBubble,
            )

            HomeBridgeContract.SCENE_WORKSPACE -> buildWorkspacePlan(
                side = side,
                liveScene = liveScene,
                pageIndex = effectivePageIndex,
                useLiveNodes = useLiveWorkspaceNodes,
                snapshot = snapshot,
                screenW = screenW,
                screenH = screenH,
                density = density,
                includeDock = includeDock,
                showBubble = showBubble,
            )

            else -> null
        }

        if (stagePlan == null || stagePlan.sprites.isEmpty()) {
            module.log(
                Log.INFO,
                TAG,
                "icon_pulldown: skipped, empty stage plan (mode=${liveScene.mode}, liveNodes=${liveScene.nodes.size})",
            )
            return false
        }

        val view = ensureView()
        if (!attachWindow(view)) {
            return false
        }

        activeSide = side
        gestureDownY = downY
        outerGutterPeakY = y
        belowZoneEnterY = Float.NaN
        pullbackAnchorY = y
        inPullback = false
        activeClusterBounds = RectF(stagePlan.clusterBounds)

        module.log(
            Log.INFO,
            TAG,
            "icon_pulldown: stage show (mode=${liveScene.mode}, page=${effectivePageIndex + 1}/${snapshot.pages.size}, " +
                "sprites=${stagePlan.sprites.size}, liveCoords=$useLiveWorkspaceNodes, folder='${liveScene.openFolderTitle}')",
        )

        view.startConvergence(stagePlan) {
            if (attached) {
                startHeartbeat()
            }
        }
        view.updatePointer(x, y)
        return true
    }

    override fun onMove(x: Float, y: Float, vx: Float, vy: Float) {
        if (!attached) return
        val view = stageView ?: return
        val (screenW, _) = readFullScreenSize()
        val density = context.resources.displayMetrics.density

        val insideCluster = activeClusterBounds.contains(x, y)
        val outerRailMaxPx = PULLBACK_OUTER_EDGE_MAX_DP * density
        val outerRailExitPx = PULLBACK_OUTER_EXIT_DP * density
        val gutterGapPx = PULLBACK_OUTER_GUTTER_GAP_DP * density
        // 视觉防误触走廊（40dp）与贴边回退轨（仅最外侧 22dp）彻底解耦，中间保留 18dp 纯中性过渡带
        val inOuterPullbackRail = if (activeSide == EdgePullDownStateMachine.Side.RIGHT) {
            x > activeClusterBounds.right + gutterGapPx && x >= screenW - outerRailMaxPx
        } else {
            x < activeClusterBounds.left - gutterGapPx && x <= outerRailMaxPx
        }
        val outsidePullbackRail = if (activeSide == EdgePullDownStateMachine.Side.RIGHT) {
            x < screenW - outerRailExitPx
        } else {
            x > outerRailExitPx
        }
        val belowCluster = y > activeClusterBounds.bottom + PULLBACK_BELOW_BUFFER_DP * density
        val movingInward = if (activeSide == EdgePullDownStateMachine.Side.RIGHT) {
            vx < -PULLBACK_INWARD_CANCEL_VX_PX
        } else {
            vx > PULLBACK_INWARD_CANCEL_VX_PX
        }
        val verticalDownDominant = vy >= PULLBACK_MIN_VELOCITY_PX &&
            vy >= abs(vx) * PULLBACK_DOWN_DOMINANCE_RATIO &&
            !movingInward

        if (!inPullback) {
            val hovered = view.updatePointer(x, y)
            // 手指位于聚拢图标阵内、悬停于任意目标上、或正向图标阵内侧移动时：纯选点态，永不触发回退
            if (insideCluster || hovered != null || movingInward) {
                outerGutterPeakY = Float.NaN
                belowZoneEnterY = Float.NaN
                return
            }

            // 1. 贴边回退轨（仅最外侧 22dp）：须满足纯竖直向下主导 + 56dp 向下死区 + >=320px/s
            var triggerPullback = false
            if (inOuterPullbackRail) {
                if (outerGutterPeakY.isNaN() || y < outerGutterPeakY) {
                    outerGutterPeakY = y
                }
                if ((y - outerGutterPeakY) >= PULLBACK_EDGE_DEADZONE_DP * density && verticalDownDominant) {
                    triggerPullback = true
                }
            } else {
                outerGutterPeakY = Float.NaN
            }

            // 2. 聚拢阵下方回退通道：越过 24dp 底部安全缓冲后再累计竖直下滑 24dp（距底行合计 48dp）
            if (!triggerPullback && belowCluster) {
                if (belowZoneEnterY.isNaN() || y < belowZoneEnterY) {
                    belowZoneEnterY = y
                }
                if ((y - belowZoneEnterY) >= PULLBACK_BELOW_DEADZONE_DP * density && verticalDownDominant) {
                    triggerPullback = true
                }
            } else if (!belowCluster) {
                belowZoneEnterY = Float.NaN
            }

            if (triggerPullback) {
                inPullback = true
                pullbackAnchorY = y
                belowZoneEnterY = Float.NaN
                // 从 progress=1f 零跳变切入 1:1 跟手回退
                val span = (gestureDownY - pullbackAnchorY).coerceAtLeast(PULLBACK_MIN_SPAN_DP * density)
                view.setDirectPullbackProgress(1f, -(vy / span))
            }
            return
        }

        // 已处于 1:1 回退态：一旦滑入图标阵、离开贴边轨向内移动、或向上拉回，立刻无跳变取消回退并恢复聚拢
        val movedInwardToCluster = outsidePullbackRail && !belowCluster && movingInward
        val pulledBackUp = y <= pullbackAnchorY - PULLBACK_RESUME_UP_DP * density ||
            (vy < PULLBACK_RESUME_VELOCITY_PX && !belowCluster)
        if (insideCluster || movedInwardToCluster || pulledBackUp) {
            inPullback = false
            outerGutterPeakY = Float.NaN
            belowZoneEnterY = Float.NaN
            view.resumeConvergence()
            view.updatePointer(x, y)
            return
        }

        val span = (gestureDownY - pullbackAnchorY).coerceAtLeast(PULLBACK_MIN_SPAN_DP * density)
        val progress = (1f - (y - pullbackAnchorY) / span).coerceIn(0f, 1f)
        val velocityHint = -(vy / span)
        view.setDirectPullbackProgress(progress, velocityHint)
    }

    override fun onCommit(x: Float, y: Float, vx: Float, vy: Float) {
        if (!attached) {
            restoreLauncherAlphaImmediate()
            return
        }
        val view = stageView ?: run {
            restoreLauncherAlphaImmediate()
            detachWindow()
            return
        }
        val density = context.resources.displayMetrics.density

        // 1. 若正在跟手回退中松手（或明显下甩且未选中任何目标），按手指实际释放速度弹簧放回桌面
        if (inPullback || view.isInDirectPullback()) {
            inPullback = false
            val span = (gestureDownY - pullbackAnchorY).coerceAtLeast(PULLBACK_MIN_SPAN_DP * density)
            val releaseVel = if (vy > 40f) -(vy / span) else -2.2f
            view.releaseToReturn(releaseVel) {
                restoreLauncherAlphaImmediate()
                detachWindow()
            }
            return
        }

        val target = view.updatePointer(x, y) ?: view.currentHoveredTarget()
        when (target) {
            is IconPullDownStageView.StageTarget.AppTarget -> {
                launchAppSafe(target.app)
                view.animateQuickFadeOut {
                    restoreLauncherAlphaImmediate()
                    detachWindow()
                }
            }

            is IconPullDownStageView.StageTarget.NativeFolderTarget -> {
                restoreLauncherAlphaImmediate()
                detachWindow()
                val nodeId = target.nodeId
                mainHandler.post {
                    val clicked = homeBridge.performNodeClick(nodeId)
                    module.log(
                        Log.INFO,
                        TAG,
                        "icon_pulldown: native expand folder '${target.title}' (nodeId=$nodeId, ok=$clicked)",
                    )
                }
            }

            null -> {
                val releaseVel = if (vy > 180f) {
                    -(vy / (PULLBACK_MIN_SPAN_DP * density))
                } else {
                    -1.4f
                }
                view.releaseToReturn(releaseVel) {
                    restoreLauncherAlphaImmediate()
                    detachWindow()
                }
            }
        }
    }

    override fun onCancel(reason: String) {
        inPullback = false
        if (!attached) {
            restoreLauncherAlphaImmediate()
            return
        }
        val view = stageView
        if (view != null) {
            view.releaseToReturn(-1.8f) {
                restoreLauncherAlphaImmediate()
                detachWindow()
            }
        } else {
            restoreLauncherAlphaImmediate()
            detachWindow()
        }
    }

    // ==================== 场景融合：主屏 WORKSPACE ====================

    private fun buildWorkspacePlan(
        side: EdgePullDownStateMachine.Side,
        liveScene: SystemServerHomeBridge.LiveScene,
        pageIndex: Int,
        useLiveNodes: Boolean,
        snapshot: LauncherSnapshot,
        screenW: Float,
        screenH: Float,
        density: Float,
        includeDock: Boolean,
        showBubble: Boolean,
    ): IconPullDownStageView.StagePlan? {
        val page = snapshot.pages.getOrNull(pageIndex) ?: snapshot.pages.firstOrNull() ?: return null
        if (page.slots.isEmpty()) return null

        val liveApps = if (useLiveNodes) {
            liveScene.nodes.filter { it.kind == HomeBridgeContract.NODE_APP }.toMutableList()
        } else {
            mutableListOf()
        }
        val liveFolders = if (useLiveNodes) {
            liveScene.nodes.filter {
                it.kind == HomeBridgeContract.NODE_SMALL_FOLDER || it.kind == HomeBridgeContract.NODE_BIG_FOLDER
            }.toMutableList()
        } else {
            mutableListOf()
        }
        val liveBigChildren = if (useLiveNodes) {
            liveScene.nodes.filter { it.kind == HomeBridgeContract.NODE_BIG_FOLDER_CHILD }.toMutableList()
        } else {
            mutableListOf()
        }
        val liveDock = liveScene.nodes
            .filter { it.kind == HomeBridgeContract.NODE_DOCK_APP || it.kind == HomeBridgeContract.NODE_DOCK_FOLDER }
            .toMutableList()

        val occupiedRows = sortedSetOf<Int>()
        for (slot in page.slots) {
            for (dy in 0 until slot.spanY) {
                occupiedRows.add(slot.cellY + dy)
            }
        }
        val rowToCompact = HashMap<Int, Int>(occupiedRows.size)
        occupiedRows.forEachIndexed { idx, row -> rowToCompact[row] = idx }

        val dockExtraRow = if (includeDock && snapshot.dockApps.isNotEmpty()) 1 else 0
        val totalCols = page.cols.coerceAtLeast(4)
        val totalRows = (occupiedRows.size + dockExtraRow).coerceAtLeast(1)

        val metrics = IconPullDownStageView.computeClusterMetrics(
            screenW = screenW,
            screenH = screenH,
            density = density,
            side = side,
            cols = totalCols,
            rows = totalRows,
        )

        val sprites = ArrayList<IconPullDownStageView.StageSprite>(48)
        val backdrops = ArrayList<IconPullDownStageView.BigFolderBackdrop>(6)

        val grid = learnedGrid ?: LearnedDesktopGrid(
            gridLeft = screenW * 0.036f,
            gridTop = screenH * 0.066f,
            cellW = (screenW - screenW * 0.072f) / totalCols,
            cellH = (screenH * 0.76f) / page.rows.coerceAtLeast(7),
        )
        val startIconSizeRef = (
            liveApps.firstOrNull()?.bounds?.let { IconPullDownStageView.iconGraphicRectFromCell(it).width() }
                ?: min(grid.cellW * 0.712f, grid.cellH * 0.72f)
            ).coerceAtLeast(48f)

        fun fallbackCellRect(cellX: Int, cellY: Int, spanX: Int = 1, spanY: Int = 1): Rect {
            val l = (grid.gridLeft + cellX * grid.cellW).toInt()
            val t = (grid.gridTop + cellY * grid.cellH).toInt()
            val r = (l + spanX * grid.cellW).toInt()
            val b = (t + spanY * grid.cellH).toInt()
            return Rect(l, t, r, b)
        }

        fun rowDelayFor(compactRow: Int): Float {
            if (totalRows <= 1) return 0f
            val distFromBottom = (totalRows - 1 - compactRow).coerceAtLeast(0)
            return (distFromBottom.toFloat() / (totalRows - 1).toFloat()) * 0.08f
        }

        fun targetRectFor(col: Int, compactRow: Int): RectF {
            val l = metrics.bounds.left + col * metrics.cellStepX
            val t = metrics.bounds.top + compactRow * metrics.cellStepY
            return RectF(l, t, l + metrics.iconSize, t + metrics.iconSize)
        }

        for (slot in page.slots) {
            val compactRow = rowToCompact[slot.cellY] ?: 0
            val delay = rowDelayFor(compactRow)

            when (slot) {
                is LauncherSlot.AppSlot -> {
                    val expectedRect = fallbackCellRect(slot.cellX, slot.cellY)
                    val live = consumeBestNode(liveApps, slot.app.title, expectedRect)
                    val startRect = IconPullDownStageView.iconGraphicRectFromCell(live?.bounds ?: expectedRect)
                    val targetRect = targetRectFor(slot.cellX, compactRow)
                    sprites.add(
                        IconPullDownStageView.StageSprite(
                            target = IconPullDownStageView.StageTarget.AppTarget(slot.app),
                            startRect = startRect,
                            targetRect = targetRect,
                            icon = repository.getOrLoadIcon(slot.app),
                            rowDelay = delay,
                        ),
                    )
                }

                is LauncherSlot.SmallFolderSlot -> {
                    val expectedRect = fallbackCellRect(slot.cellX, slot.cellY)
                    val live = consumeBestNode(liveFolders, slot.title, expectedRect)
                    val startRect = IconPullDownStageView.iconGraphicRectFromCell(live?.bounds ?: expectedRect)
                    val targetRect = targetRectFor(slot.cellX, compactRow)
                    // HyperOS 4 1×1 小文件夹：3×3 最多 9 个真实主题子图标
                    val previews = slot.children.take(9).mapNotNull { repository.getOrLoadIcon(it) }
                    sprites.add(
                        IconPullDownStageView.StageSprite(
                            target = IconPullDownStageView.StageTarget.NativeFolderTarget(
                                nodeId = live?.nodeId ?: -1L,
                                folderId = slot.id,
                                title = slot.title,
                            ),
                            startRect = startRect,
                            targetRect = targetRect,
                            icon = null,
                            previewIcons = previews,
                            isSmallFolder = true,
                            rowDelay = delay,
                        ),
                    )
                }

                is LauncherSlot.BigFolderSlot -> {
                    val expectedRect = fallbackCellRect(slot.cellX, slot.cellY, slot.spanX, slot.spanY)
                    val liveFolder = consumeBestNode(liveFolders, slot.title, expectedRect)
                    val folderBounds = liveFolder?.bounds ?: expectedRect
                    val startBackdrop = IconPullDownStageView.bigFolderBackdropRectFromSpan(
                        cellBounds = folderBounds,
                        spanX = slot.spanX,
                        spanY = slot.spanY,
                    )

                    val tLeft = metrics.bounds.left + slot.cellX * metrics.cellStepX
                    val tTop = metrics.bounds.top + compactRow * metrics.cellStepY
                    val tWidth = slot.spanX * metrics.cellStepX - metrics.colGap
                    val tHeight = slot.spanY * metrics.cellStepY - metrics.rowGap
                    val targetBackdrop = RectF(tLeft, tTop, tLeft + tWidth, tTop + tHeight)
                    backdrops.add(IconPullDownStageView.BigFolderBackdrop(startBackdrop, targetBackdrop, delay))

                    // 按 HyperOS 4 实测比例统一 2×2 与 2×1 子图标尺寸与三列纵轴（481px: padX=28, sub=125, gap=25）
                    val isWideBar = slot.innerRows == 1
                    val targetPadX = targetBackdrop.width() * BIG_FOLDER_INNER_PAD_X_RATIO
                    val targetSubSize = min(
                        targetBackdrop.width() * BIG_FOLDER_SUB_ICON_RATIO,
                        targetBackdrop.height() * (if (isWideBar) 0.74f else 0.28f),
                    )
                    val targetGapX = if (slot.innerCols > 1) {
                        ((targetBackdrop.width() - targetPadX * 2f - slot.innerCols * targetSubSize) / (slot.innerCols - 1))
                            .coerceAtLeast(2f)
                    } else {
                        0f
                    }
                    val targetPadY = if (isWideBar) {
                        ((targetBackdrop.height() - targetSubSize) * 0.5f).coerceAtLeast(2f)
                    } else {
                        targetBackdrop.height() * BIG_FOLDER_INNER_PAD_Y_RATIO
                    }
                    val targetGapY = if (slot.innerRows > 1) {
                        ((targetBackdrop.height() - targetPadY * 2f - slot.innerRows * targetSubSize) / (slot.innerRows - 1))
                            .coerceAtLeast(2f)
                    } else {
                        0f
                    }

                    val startPadX = startBackdrop.width() * BIG_FOLDER_INNER_PAD_X_RATIO
                    val startSubSize = min(
                        startBackdrop.width() * BIG_FOLDER_SUB_ICON_RATIO,
                        startBackdrop.height() * (if (isWideBar) 0.74f else 0.28f),
                    )
                    val startGapX = if (slot.innerCols > 1) {
                        ((startBackdrop.width() - startPadX * 2f - slot.innerCols * startSubSize) / (slot.innerCols - 1))
                            .coerceAtLeast(2f)
                    } else {
                        0f
                    }
                    val startPadY = if (isWideBar) {
                        ((startBackdrop.height() - startSubSize) * 0.5f).coerceAtLeast(2f)
                    } else {
                        startBackdrop.height() * BIG_FOLDER_INNER_PAD_Y_RATIO
                    }
                    val startGapY = if (slot.innerRows > 1) {
                        ((startBackdrop.height() - startPadY * 2f - slot.innerRows * startSubSize) / (slot.innerRows - 1))
                            .coerceAtLeast(2f)
                    } else {
                        0f
                    }

                    fun subCellRect(
                        backdrop: RectF,
                        padX: Float,
                        padY: Float,
                        subSize: Float,
                        gapX: Float,
                        gapY: Float,
                        col: Int,
                        row: Int,
                    ): RectF {
                        val l = backdrop.left + padX + col * (subSize + gapX)
                        val t = backdrop.top + padY + row * (subSize + gapY)
                        return RectF(l, t, l + subSize, t + subSize)
                    }

                    // 第二重实时保险：结合实时无障碍语义树 liveBigChildren 校验并纠偏大文件夹前 directCapacity 格的实时槽位与顺序，
                    // 即便 Rust 桌面刚拖动完尚未落盘 SQLite WAL，也能 0 延迟与屏幕上肉眼所见顺序保持 100% 一致。
                    val directCapacity = slot.directApps.size
                    val folderLiveChildren = if (useLiveNodes) {
                        extractBigFolderChildren(liveBigChildren, slot.title, folderBounds)
                    } else {
                        emptyList()
                    }
                    val remainingChildren = slot.children.toMutableList()
                    val resolvedApps = arrayOfNulls<LauncherAppItem>(directCapacity)
                    val resolvedLiveNodes = arrayOfNulls<SystemServerHomeBridge.LiveNode>(directCapacity)
                    val stepX = (startSubSize + startGapX).coerceAtLeast(1f)
                    val stepY = (startSubSize + startGapY).coerceAtLeast(1f)

                    if (folderLiveChildren.isNotEmpty() && directCapacity > 0) {
                        val overflowSlotIdx = if (slot.hasOverflowExpandCell) slot.capacity - 1 else -1
                        for (childNode in folderLiveChildren) {
                            val cx = childNode.bounds.centerX().toFloat()
                            val cy = childNode.bounds.centerY().toFloat()
                            val col = ((cx - (startBackdrop.left + startPadX + startSubSize * 0.5f)) / stepX)
                                .let { kotlin.math.round(it).toInt() }
                                .coerceIn(0, slot.innerCols - 1)
                            val row = ((cy - (startBackdrop.top + startPadY + startSubSize * 0.5f)) / stepY)
                                .let { kotlin.math.round(it).toInt() }
                                .coerceIn(0, slot.innerRows - 1)
                            val slotIdx = row * slot.innerCols + col
                            if (slotIdx < 0 || slotIdx >= directCapacity || slotIdx == overflowSlotIdx) continue
                            if (resolvedApps[slotIdx] != null) continue
                            val matchIdx = remainingChildren.indexOfFirst {
                                it.title.equals(childNode.label.trim(), ignoreCase = true)
                            }
                            val matchedApp = if (matchIdx >= 0) {
                                remainingChildren.removeAt(matchIdx)
                            } else {
                                repository.findAppByTitle(childNode.label, preferredPage = page, snapshot = snapshot)
                            }
                            if (matchedApp != null) {
                                resolvedApps[slotIdx] = matchedApp
                                resolvedLiveNodes[slotIdx] = childNode
                            }
                        }
                    }

                    for (i in 0 until directCapacity) {
                        val app = resolvedApps[i]
                            ?: (if (remainingChildren.isNotEmpty()) remainingChildren.removeAt(0) else null)
                            ?: continue
                        val col = i % slot.innerCols
                        val row = i / slot.innerCols

                        val liveChild = resolvedLiveNodes[i]
                        val startChildRect = if (liveChild != null) {
                            RectF(liveChild.bounds)
                        } else {
                            subCellRect(startBackdrop, startPadX, startPadY, startSubSize, startGapX, startGapY, col, row)
                        }
                        val targetChildRect = subCellRect(
                            targetBackdrop, targetPadX, targetPadY, targetSubSize, targetGapX, targetGapY, col, row,
                        )

                        sprites.add(
                            IconPullDownStageView.StageSprite(
                                target = IconPullDownStageView.StageTarget.AppTarget(app),
                                startRect = startChildRect,
                                targetRect = targetChildRect,
                                icon = repository.getOrLoadIcon(app),
                                rowDelay = delay,
                            ),
                        )
                    }

                    if (slot.hasOverflowExpandCell) {
                        val lastIdx = slot.capacity - 1
                        val col = lastIdx % slot.innerCols
                        val row = lastIdx / slot.innerCols
                        val startOverflowRect = subCellRect(
                            startBackdrop, startPadX, startPadY, startSubSize, startGapX, startGapY, col, row,
                        )
                        val targetOverflowRect = subCellRect(
                            targetBackdrop, targetPadX, targetPadY, targetSubSize, targetGapX, targetGapY, col, row,
                        )
                        // HyperOS 4 大文件夹超限末格：2×2 渲染未被前 directCapacity 格占用的后续子应用缩略图标
                        val overflowPreviews = remainingChildren
                            .take(4)
                            .mapNotNull { repository.getOrLoadIcon(it) }
                        sprites.add(
                            IconPullDownStageView.StageSprite(
                                target = IconPullDownStageView.StageTarget.NativeFolderTarget(
                                    nodeId = liveFolder?.nodeId ?: -1L,
                                    folderId = slot.id,
                                    title = slot.title,
                                ),
                                startRect = startOverflowRect,
                                targetRect = targetOverflowRect,
                                icon = null,
                                previewIcons = overflowPreviews,
                                isOverflowBadge = true,
                                rowDelay = delay,
                            ),
                        )
                    }
                }
            }
        }

        if (dockExtraRow == 1) {
            val dockRow = totalRows - 1
            val dockApps = snapshot.dockApps.take(totalCols)
            val dockY = (screenH * 0.855f).toInt()
            val dockStepX = screenW / dockApps.size.coerceAtLeast(1)
            dockApps.forEachIndexed { idx, app ->
                val expected = Rect(
                    (idx * dockStepX).toInt(),
                    dockY,
                    ((idx + 1) * dockStepX).toInt(),
                    (dockY + grid.cellH).toInt(),
                )
                val live = consumeBestNode(liveDock, app.title, expected)
                val startRect = IconPullDownStageView.iconGraphicRectFromCell(live?.bounds ?: expected)
                val targetRect = targetRectFor(idx, dockRow)
                sprites.add(
                    IconPullDownStageView.StageSprite(
                        target = IconPullDownStageView.StageTarget.AppTarget(app),
                        startRect = startRect,
                        targetRect = targetRect,
                        icon = repository.getOrLoadIcon(app),
                        rowDelay = 0f,
                    ),
                )
            }
        }

        return IconPullDownStageView.StagePlan(
            isOpenFolderMode = false,
            side = side,
            pageIndex = pageIndex,
            totalPages = snapshot.pages.size.coerceAtLeast(1),
            sprites = sprites,
            bigFolderBackdrops = backdrops,
            clusterBounds = metrics.bounds,
            startIconSizeRef = startIconSizeRef,
            targetIconSizeRef = metrics.iconSize,
            hitCellStep = min(metrics.cellStepX, metrics.cellStepY),
            showLabelBubble = showBubble,
        )
    }

    // ==================== 场景融合：原生文件夹展开态 OPEN_FOLDER ====================

    private fun buildOpenFolderPlan(
        side: EdgePullDownStateMachine.Side,
        liveScene: SystemServerHomeBridge.LiveScene,
        snapshot: LauncherSnapshot,
        screenW: Float,
        screenH: Float,
        density: Float,
        showBubble: Boolean,
    ): IconPullDownStageView.StagePlan? {
        val liveItems = liveScene.nodes.filter { it.kind == HomeBridgeContract.NODE_OPEN_FOLDER_APP }
        if (liveItems.isEmpty()) return null

        val folderChildren = repository.findFolderChildren(
            folderTitle = liveScene.openFolderTitle,
            visibleAppTitles = liveItems.map { it.label },
            snapshot = snapshot,
        ).toMutableList()

        val matched = ArrayList<Pair<SystemServerHomeBridge.LiveNode, LauncherAppItem>>(liveItems.size)
        for (node in liveItems) {
            val idx = folderChildren.indexOfFirst { it.title.equals(node.label, ignoreCase = true) }
            val app = if (idx >= 0) {
                folderChildren.removeAt(idx)
            } else {
                repository.findAppByTitle(node.label, preferredPage = null, snapshot = snapshot)
            }
            if (app != null) {
                matched.add(node to app)
            }
        }
        if (matched.isEmpty()) return null

        val cols = if (matched.size <= 9) 3 else 4
        val rows = IconPullDownStageView.rowsForCount(matched.size, cols)
        val metrics = IconPullDownStageView.computeClusterMetrics(
            screenW = screenW,
            screenH = screenH,
            density = density,
            side = side,
            cols = cols,
            rows = rows,
        )

        val sprites = ArrayList<IconPullDownStageView.StageSprite>(matched.size)
        matched.forEachIndexed { index, (node, app) ->
            val col = index % cols
            val row = index / cols
            val startRect = IconPullDownStageView.iconGraphicRectFromCell(node.bounds)
            val l = metrics.bounds.left + col * metrics.cellStepX
            val t = metrics.bounds.top + row * metrics.cellStepY
            val targetRect = RectF(l, t, l + metrics.iconSize, t + metrics.iconSize)
            val distFromBottom = (rows - 1 - row).coerceAtLeast(0)
            val delay = if (rows <= 1) 0f else (distFromBottom.toFloat() / (rows - 1).toFloat()) * 0.08f
            sprites.add(
                IconPullDownStageView.StageSprite(
                    target = IconPullDownStageView.StageTarget.AppTarget(app),
                    startRect = startRect,
                    targetRect = targetRect,
                    icon = repository.getOrLoadIcon(app),
                    rowDelay = delay,
                ),
            )
        }

        val startIconSizeRef = sprites.firstOrNull()?.startRect?.width()?.coerceAtLeast(48f) ?: metrics.iconSize
        return IconPullDownStageView.StagePlan(
            isOpenFolderMode = true,
            side = side,
            pageIndex = lastConfirmedPageIndex.coerceAtLeast(0),
            totalPages = snapshot.pages.size.coerceAtLeast(1),
            sprites = sprites,
            bigFolderBackdrops = emptyList(),
            clusterBounds = metrics.bounds,
            startIconSizeRef = startIconSizeRef,
            targetIconSizeRef = metrics.iconSize,
            hitCellStep = min(metrics.cellStepX, metrics.cellStepY),
            showLabelBubble = showBubble,
        )
    }

    /** 从新鲜语义树中自动学习本机 1px 精确桌面网格参数，供切屏瞬间纠偏回退使用。 */
    private fun updateLearnedGridFromLiveScene(
        liveScene: SystemServerHomeBridge.LiveScene,
        page: LauncherScreenPage?,
    ) {
        if (page == null) return
        val liveApps = liveScene.nodes.filter { it.kind == HomeBridgeContract.NODE_APP }
        if (liveApps.size < 2) return
        val matched = ArrayList<Pair<LauncherSlot.AppSlot, Rect>>()
        for (slot in page.slots) {
            if (slot !is LauncherSlot.AppSlot) continue
            val node = liveApps.firstOrNull { it.label.equals(slot.app.title, ignoreCase = true) } ?: continue
            matched.add(slot to node.bounds)
        }
        if (matched.size < 2) return

        var cellW = matched.first().second.width().toFloat()
        var cellH = matched.first().second.height().toFloat()
        var gridLeft = matched.first().second.left - matched.first().first.cellX * cellW
        var gridTop = matched.first().second.top - matched.first().first.cellY * cellH

        for (i in 0 until matched.size) {
            for (j in i + 1 until matched.size) {
                val dx = matched[j].first.cellX - matched[i].first.cellX
                if (dx != 0) {
                    val stepX = (matched[j].second.left - matched[i].second.left).toFloat() / dx
                    if (stepX > 120f) {
                        cellW = stepX
                        gridLeft = matched[i].second.left - matched[i].first.cellX * cellW
                    }
                }
                val dy = matched[j].first.cellY - matched[i].first.cellY
                if (dy != 0) {
                    val stepY = (matched[j].second.top - matched[i].second.top).toFloat() / dy
                    if (stepY > 120f) {
                        cellH = stepY
                        gridTop = matched[i].second.top - matched[i].first.cellY * cellH
                    }
                }
            }
        }
        learnedGrid = LearnedDesktopGrid(gridLeft, gridTop, cellW, cellH)
    }

    private fun consumeBestNode(
        pool: MutableList<SystemServerHomeBridge.LiveNode>,
        title: String,
        expectedRect: Rect,
    ): SystemServerHomeBridge.LiveNode? {
        if (pool.isEmpty()) return null
        val needle = title.trim()
        val sameNameIndices = ArrayList<Int>()
        for (i in pool.indices) {
            if (needle.isNotEmpty() && pool[i].label.equals(needle, ignoreCase = true)) {
                sameNameIndices.add(i)
            }
        }
        if (sameNameIndices.isNotEmpty()) {
            val bestIdx = sameNameIndices.minBy { idx ->
                val b = pool[idx].bounds
                abs(b.centerX() - expectedRect.centerX()) + abs(b.centerY() - expectedRect.centerY())
            }
            return pool.removeAt(bestIdx)
        }
        var bestIdx = -1
        var bestDist = Int.MAX_VALUE
        for (i in pool.indices) {
            val b = pool[i].bounds
            val dist = abs(b.centerX() - expectedRect.centerX()) + abs(b.centerY() - expectedRect.centerY())
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
            }
        }
        return if (bestIdx >= 0 && bestDist < 220) pool.removeAt(bestIdx) else null
    }

    private fun extractBigFolderChildren(
        pool: MutableList<SystemServerHomeBridge.LiveNode>,
        folderTitle: String,
        folderBounds: Rect,
    ): List<SystemServerHomeBridge.LiveNode> {
        if (pool.isEmpty()) return emptyList()
        val matched = ArrayList<SystemServerHomeBridge.LiveNode>(10)
        val it = pool.iterator()
        while (it.hasNext()) {
            val candidate = it.next()
            val insideFolder = folderBounds.contains(candidate.bounds.centerX(), candidate.bounds.centerY())
            val sameFolder = folderTitle.isNotBlank() && candidate.parentLabel.equals(folderTitle, ignoreCase = true)
            if (insideFolder || sameFolder) {
                matched.add(candidate)
                it.remove()
            }
        }
        return matched
    }

    // ==================== 窗口、跨图层透明度融合与心跳保活 ====================

    private fun ensureView(): IconPullDownStageView {
        stageView?.let { return it }
        val view = IconPullDownStageView(
            context = context,
            callbacks = object : IconPullDownStageView.Callbacks {
                override fun onHoverTargetChanged(target: IconPullDownStageView.StageTarget?) {
                    if (target != null) performTickHaptic()
                }

                override fun onLauncherAlphaRequested(alpha: Float) {
                    applyLauncherAlphaThrottled(alpha)
                }
            },
            wallpaperBlurEngine = wallpaperBlurEngine,
            glassShader = glassShader,
        )
        stageView = view
        return view
    }

    private fun applyLauncherAlphaThrottled(rawAlpha: Float) {
        if (!attached) return
        val alpha = when {
            rawAlpha <= 0.01f -> 0f
            rawAlpha >= 0.99f -> 1f
            else -> rawAlpha
        }
        val isEndpoint = alpha == 0f || alpha == 1f
        if (!isEndpoint && abs(alpha - lastAppliedLauncherAlpha) < ALPHA_THROTTLE_STEP) return
        if (isEndpoint && alpha == lastAppliedLauncherAlpha) return
        lastAppliedLauncherAlpha = alpha
        homeBridge.setLauncherAlpha(alpha)
        if (alpha < 0.999f) {
            startHeartbeat()
        } else {
            stopHeartbeat()
        }
    }

    private fun restoreLauncherAlphaImmediate() {
        stopHeartbeat()
        if (lastAppliedLauncherAlpha < 0.999f) {
            lastAppliedLauncherAlpha = 1f
            homeBridge.setLauncherAlpha(1f)
        }
    }

    private fun startHeartbeat() {
        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS)
    }

    private fun stopHeartbeat() {
        mainHandler.removeCallbacks(heartbeatRunnable)
    }

    private fun attachWindow(view: IconPullDownStageView): Boolean {
        val wm = windowManager ?: return false
        val params = buildLayoutParams()
        return try {
            if (!attached) {
                wm.addView(view, params)
                attached = true
            } else {
                wm.updateViewLayout(view, params)
            }
            true
        } catch (t: Throwable) {
            module.log(Log.ERROR, TAG, "icon_pulldown: attach stage window failed", t)
            attached = false
            false
        }
    }

    private fun detachWindow() {
        stopHeartbeat()
        val wm = windowManager ?: return
        val view = stageView ?: return
        if (!attached) return
        try {
            wm.removeViewImmediate(view)
        } catch (_: Throwable) {
            // ignore
        } finally {
            attached = false
            inPullback = false
        }
    }

    private fun readFullScreenSize(): Pair<Float, Float> {
        try {
            val bounds = windowManager?.currentWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width().toFloat() to bounds.height().toFloat()
            }
        } catch (_: Throwable) {
            // fallback
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = WINDOW_TITLE
        alpha = 1.0f
        // 取消系统栏内边距裁切，确保窗口 Frame 严格等于完整物理屏幕（如 1220×2656），与壁纸与桌面 0px 对齐
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        // 依托 com.android.systemui 的 INTERNAL_SYSTEM_WINDOW 权限声明 TRUSTED_OVERLAY，
        // 彻底解除 DisplayPolicy 对 NOT_TOUCHABLE 悬浮窗的 alpha=0.8 强行压暗与壁纸穿透！
        applyTrustedOverlayFlag(this)
    }

    private fun applyTrustedOverlayFlag(params: WindowManager.LayoutParams) {
        try {
            val m = WindowManager.LayoutParams::class.java.getMethod("setTrustedOverlay")
            m.invoke(params)
            return
        } catch (_: Throwable) {
            // fallback to privateFlags bitfield
        }
        try {
            val f = WindowManager.LayoutParams::class.java.getField("privateFlags")
            val cur = f.getInt(params)
            f.setInt(params, cur or PRIVATE_FLAG_TRUSTED_OVERLAY)
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: setTrustedOverlay failed, window may clamp to alpha=0.8", t)
        }
    }

    private fun launchAppSafe(app: LauncherAppItem) {
        var method = "intent"
        val launched = try {
            val intent = Intent.parseUri(app.intentUri, 0)
            val shortcutId = intent.getStringExtra(EXTRA_SHORTCUT_ID)
            val targetPkg = intent.`package` ?: intent.component?.packageName ?: app.packageName
            if (!shortcutId.isNullOrBlank() && targetPkg.isNotBlank() && launcherApps != null) {
                try {
                    launcherApps.startShortcut(targetPkg, shortcutId, null, null, Process.myUserHandle())
                    method = "deep_shortcut"
                    true
                } catch (_: Throwable) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    true
                }
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }
        } catch (_: Throwable) {
            try {
                val fallback = context.packageManager.getLaunchIntentForPackage(app.packageName)
                if (fallback != null) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(fallback)
                    method = "fallback_pkg"
                    true
                } else {
                    false
                }
            } catch (_: Throwable) {
                false
            }
        }
        module.log(
            Log.INFO,
            TAG,
            "icon_pulldown: launch app '${app.title}' (${app.packageName}, via=$method) ok=$launched",
        )
    }

    private fun performTickHaptic() {
        if (!readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_HAPTIC, true)) return
        try {
            vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun readBooleanPref(key: String, defaultValue: Boolean): Boolean = try {
        HyperDuskPrefs.getBoolean(key, defaultValue)
    } catch (_: Throwable) {
        defaultValue
    }

    private companion object {
        const val TAG = HyperDuskKeys.TAG
        const val WINDOW_TITLE = "HyperDuskIconPullDownStage"
        const val EXTRA_SHORTCUT_ID = "shortcut_id"

        const val SWIPE_ACCUMULATE_WINDOW_MS = 1_200L
        const val STALE_PAGE_WINDOW_MS = 1_400L
        const val FIRST_SWIPE_BLIND_WINDOW_MS = 950L
        const val HEARTBEAT_INTERVAL_MS = 4_000L
        const val ALPHA_THROTTLE_STEP = 0.05f

        const val PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000
        const val BIG_FOLDER_INNER_PAD_X_RATIO = 0.0582f
        const val BIG_FOLDER_INNER_PAD_Y_RATIO = 0.0600f
        const val BIG_FOLDER_SUB_ICON_RATIO = 0.2599f

        const val PULLBACK_OUTER_EDGE_MAX_DP = 22f
        const val PULLBACK_OUTER_EXIT_DP = 26f
        const val PULLBACK_OUTER_GUTTER_GAP_DP = 4f
        const val PULLBACK_EDGE_DEADZONE_DP = 56f
        const val PULLBACK_BELOW_BUFFER_DP = 24f
        const val PULLBACK_BELOW_DEADZONE_DP = 24f
        const val PULLBACK_RESUME_UP_DP = 10f
        const val PULLBACK_MIN_VELOCITY_PX = 320f
        const val PULLBACK_DOWN_DOMINANCE_RATIO = 1.60f
        const val PULLBACK_INWARD_CANCEL_VX_PX = 120f
        const val PULLBACK_RESUME_VELOCITY_PX = -320f
        const val PULLBACK_MIN_SPAN_DP = 115f
    }
}
