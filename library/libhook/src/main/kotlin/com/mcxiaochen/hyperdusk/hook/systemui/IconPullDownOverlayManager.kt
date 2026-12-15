package com.mcxiaochen.hyperdusk.hook.systemui

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import com.mcxiaochen.hyperdusk.config.HomeBridgeContract
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import io.github.libxposed.api.XposedModule
import kotlin.math.abs
import kotlin.math.min

/**
 * `SystemUI` 侧图标下沉舞台生命周期管理器（ColorOS 14 原位聚拢架构）。
 *
 * 协同 [SystemServerHomeBridge] 与 [LauncherLayoutRepository]：
 *  1. 触发瞬间同步查询 `com.miui.home` 实时语义场景（自动感知当前页码 / 原生文件夹展开态 / 1px 坐标）；
 *  2. 融合 `LauncherProvider` 的 `144px` 图标缓存与 `intentUri`，构建每个图标独立的原位飞落轨迹；
 *  3. 第 0 帧提交后即刻通过 `SurfaceControl` 隐去原生桌面图层，保留底层实时壁纸，杜绝重影；
 *  4. 松手命中 App 直开、命中文件夹恢复桌面并派发原生 `ACTION_CLICK` 展开、命中空白则原位弹簧回弹。
 */
internal class IconPullDownOverlayManager(
    private val module: XposedModule,
    private val context: Context,
    private val repository: LauncherLayoutRepository,
    private val homeBridge: SystemServerHomeBridge,
) : IconPullDownInputController.OverlaySink {

    private val windowManager: WindowManager? =
        context.getSystemService(WindowManager::class.java)
    private val vibrator: Vibrator? =
        context.getSystemService(Vibrator::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var stageView: IconPullDownStageView? = null
    private var attached: Boolean = false
    private var launcherHidden: Boolean = false

    override fun onActivated(side: EdgePullDownStateMachine.Side, x: Float, y: Float): Boolean {
        val snapshot = repository.getSnapshot()
        if (snapshot.pages.isEmpty()) {
            module.log(Log.WARN, TAG, "icon_pulldown: skipped, launcher snapshot empty")
            return false
        }

        val liveScene = homeBridge.queryLiveScene()
        if (!liveScene.bridgeAvailable) {
            module.log(
                Log.WARN,
                TAG,
                "icon_pulldown: system_server HomeBridge unavailable (please reboot device once to activate updated system_server hook)",
            )
            return false
        }
        if (liveScene.mode == HomeBridgeContract.SCENE_NOT_READY) {
            module.log(Log.INFO, TAG, "icon_pulldown: skipped, launcher scene not ready (edit/minus1/drawer)")
            return false
        }

        val dm = context.resources.displayMetrics
        val includeDock = readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_INCLUDE_DOCK, false)
        val showBubble = readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_LABEL_BUBBLE, true)

        val stagePlan = when (liveScene.mode) {
            HomeBridgeContract.SCENE_OPEN_FOLDER -> buildOpenFolderPlan(
                side = side,
                liveScene = liveScene,
                snapshot = snapshot,
                screenW = dm.widthPixels.toFloat(),
                screenH = dm.heightPixels.toFloat(),
                density = dm.density,
                showBubble = showBubble,
            )

            HomeBridgeContract.SCENE_WORKSPACE -> buildWorkspacePlan(
                side = side,
                liveScene = liveScene,
                snapshot = snapshot,
                screenW = dm.widthPixels.toFloat(),
                screenH = dm.heightPixels.toFloat(),
                density = dm.density,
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

        module.log(
            Log.INFO,
            TAG,
            "icon_pulldown: stage show (mode=${liveScene.mode}, page=${liveScene.pageIndex + 1}/${liveScene.totalPages}, " +
                "sprites=${stagePlan.sprites.size}, folder='${liveScene.openFolderTitle}')",
        )

        view.startConvergence(stagePlan) {
            if (attached) {
                launcherHidden = homeBridge.setLauncherAlpha(0f)
            }
        }
        view.updatePointer(x, y)
        return true
    }

    override fun onMove(x: Float, y: Float) {
        if (!attached) return
        stageView?.updatePointer(x, y)
    }

    override fun onCommit(x: Float, y: Float) {
        if (!attached) {
            restoreLauncherAlphaIfNeeded()
            return
        }
        val view = stageView ?: run {
            restoreLauncherAlphaIfNeeded()
            detachWindow()
            return
        }
        val target = view.updatePointer(x, y) ?: view.currentHoveredTarget()
        when (target) {
            is IconPullDownStageView.StageTarget.AppTarget -> {
                launchAppSafe(target.app)
                // 应用启动动画接管前短淡出舞台，并确保恢复桌面透明度
                view.animateQuickFadeOut {
                    restoreLauncherAlphaIfNeeded()
                    detachWindow()
                }
            }

            is IconPullDownStageView.StageTarget.NativeFolderTarget -> {
                // 方案 A：立即恢复原生桌面并派发原生节点点击，展开真正的 HyperOS 文件夹
                restoreLauncherAlphaIfNeeded()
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
                view.animateReturnToDesktop {
                    restoreLauncherAlphaIfNeeded()
                    detachWindow()
                }
            }
        }
    }

    override fun onCancel(reason: String) {
        if (!attached) {
            restoreLauncherAlphaIfNeeded()
            return
        }
        val view = stageView
        if (view != null) {
            view.animateReturnToDesktop {
                restoreLauncherAlphaIfNeeded()
                detachWindow()
            }
        } else {
            restoreLauncherAlphaIfNeeded()
            detachWindow()
        }
    }

    // ==================== 场景融合：主屏 WORKSPACE ====================

    private fun buildWorkspacePlan(
        side: EdgePullDownStateMachine.Side,
        liveScene: SystemServerHomeBridge.LiveScene,
        snapshot: LauncherSnapshot,
        screenW: Float,
        screenH: Float,
        density: Float,
        includeDock: Boolean,
        showBubble: Boolean,
    ): IconPullDownStageView.StagePlan? {
        val page = snapshot.pages.getOrNull(liveScene.pageIndex) ?: snapshot.pages.firstOrNull() ?: return null
        if (page.slots.isEmpty()) return null

        // 1. 建立当前屏活节点索引（消费式匹配，防止同名条目冲突）
        val liveApps = liveScene.nodes
            .filter { it.kind == HomeBridgeContract.NODE_APP }
            .toMutableList()
        val liveFolders = liveScene.nodes
            .filter { it.kind == HomeBridgeContract.NODE_SMALL_FOLDER || it.kind == HomeBridgeContract.NODE_BIG_FOLDER }
            .toMutableList()
        val liveBigChildren = liveScene.nodes
            .filter { it.kind == HomeBridgeContract.NODE_BIG_FOLDER_CHILD }
            .toMutableList()
        val liveDock = liveScene.nodes
            .filter { it.kind == HomeBridgeContract.NODE_DOCK_APP || it.kind == HomeBridgeContract.NODE_DOCK_FOLDER }
            .toMutableList()

        // 2. 压缩主屏有效行号（剔除上方纯小组件造成的整行空白，图标紧密聚拢到拇指区）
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

        // 估算标准桌面格子（仅作个别未出现在语义树中的极少数条目兜底）
        val fallbackGridLeft = screenW * 0.036f
        val fallbackGridTop = screenH * 0.066f
        val fallbackCellW = (screenW - fallbackGridLeft * 2f) / totalCols
        val fallbackCellH = (screenH * 0.76f) / page.rows.coerceAtLeast(6)

        fun fallbackCellRect(cellX: Int, cellY: Int, spanX: Int = 1, spanY: Int = 1): Rect {
            val l = (fallbackGridLeft + cellX * fallbackCellW).toInt()
            val t = (fallbackGridTop + cellY * fallbackCellH).toInt()
            val r = (l + spanX * fallbackCellW).toInt()
            val b = (t + spanY * fallbackCellH).toInt()
            return Rect(l, t, r, b)
        }

        fun rowDelayFor(compactRow: Int): Float {
            if (totalRows <= 1) return 0f
            val distFromBottom = (totalRows - 1 - compactRow).coerceAtLeast(0)
            return (distFromBottom.toFloat() / (totalRows - 1).toFloat()) * 0.14f
        }

        fun targetRectFor(col: Int, compactRow: Int): RectF {
            val l = metrics.bounds.left + col * metrics.cellStep
            val t = metrics.bounds.top + compactRow * metrics.cellStep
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
                            bitmap = repository.getCachedIcon(slot.app),
                            rowDelay = delay,
                        ),
                    )
                }

                is LauncherSlot.SmallFolderSlot -> {
                    val expectedRect = fallbackCellRect(slot.cellX, slot.cellY)
                    val live = consumeBestNode(liveFolders, slot.title, expectedRect)
                    val startRect = IconPullDownStageView.iconGraphicRectFromCell(live?.bounds ?: expectedRect)
                    val targetRect = targetRectFor(slot.cellX, compactRow)
                    val previews = slot.children.take(4).mapNotNull { repository.getCachedIcon(it) }
                    sprites.add(
                        IconPullDownStageView.StageSprite(
                            target = IconPullDownStageView.StageTarget.NativeFolderTarget(
                                nodeId = live?.nodeId ?: -1L,
                                folderId = slot.id,
                                title = slot.title,
                            ),
                            startRect = startRect,
                            targetRect = targetRect,
                            bitmap = null,
                            previewBitmaps = previews,
                            isSmallFolder = true,
                            rowDelay = delay,
                        ),
                    )
                }

                is LauncherSlot.BigFolderSlot -> {
                    val expectedRect = fallbackCellRect(slot.cellX, slot.cellY, slot.spanX, slot.spanY)
                    val liveFolder = consumeBestNode(liveFolders, slot.title, expectedRect)
                    val folderBounds = liveFolder?.bounds ?: expectedRect
                    val startBackdrop = IconPullDownStageView.bigFolderBackdropRectFromCell(folderBounds)

                    val tLeft = metrics.bounds.left + slot.cellX * metrics.cellStep
                    val tTop = metrics.bounds.top + compactRow * metrics.cellStep
                    val tWidth = slot.spanX * metrics.cellStep - metrics.gap
                    val tHeight = slot.spanY * metrics.cellStep - metrics.gap
                    val targetBackdrop = RectF(tLeft, tTop, tLeft + tWidth, tTop + tHeight)
                    backdrops.add(IconPullDownStageView.BigFolderBackdrop(startBackdrop, targetBackdrop, delay))

                    val innerPad = 5f * density
                    val innerW = (targetBackdrop.width() - innerPad * 2f).coerceAtLeast(16f)
                    val innerH = (targetBackdrop.height() - innerPad * 2f).coerceAtLeast(16f)
                    val subCellW = innerW / slot.innerCols
                    val subCellH = innerH / slot.innerRows
                    val subIconSize = min(subCellW, subCellH) * 0.82f

                    val startInnerPad = startBackdrop.width() * 0.06f
                    val startSubW = (startBackdrop.width() - startInnerPad * 2f) / slot.innerCols
                    val startSubH = (startBackdrop.height() - startInnerPad * 2f) / slot.innerRows
                    val startSubSize = min(startSubW, startSubH) * 0.82f

                    val directApps = slot.directApps
                    for (i in directApps.indices) {
                        val app = directApps[i]
                        val col = i % slot.innerCols
                        val row = i / slot.innerCols

                        val liveChild = consumeBigFolderChild(liveBigChildren, slot.title, app.title, folderBounds)
                        val startChildRect = if (liveChild != null) {
                            RectF(liveChild.bounds)
                        } else {
                            val scx = startBackdrop.left + startInnerPad + (col + 0.5f) * startSubW
                            val scy = startBackdrop.top + startInnerPad + (row + 0.5f) * startSubH
                            RectF(
                                scx - startSubSize / 2f,
                                scy - startSubSize / 2f,
                                scx + startSubSize / 2f,
                                scy + startSubSize / 2f,
                            )
                        }

                        val tcx = targetBackdrop.left + innerPad + (col + 0.5f) * subCellW
                        val tcy = targetBackdrop.top + innerPad + (row + 0.5f) * subCellH
                        val targetChildRect = RectF(
                            tcx - subIconSize / 2f,
                            tcy - subIconSize / 2f,
                            tcx + subIconSize / 2f,
                            tcy + subIconSize / 2f,
                        )

                        sprites.add(
                            IconPullDownStageView.StageSprite(
                                target = IconPullDownStageView.StageTarget.AppTarget(app),
                                startRect = startChildRect,
                                targetRect = targetChildRect,
                                bitmap = repository.getCachedIcon(app),
                                rowDelay = delay,
                            ),
                        )
                    }

                    if (slot.hasOverflowExpandCell) {
                        val lastIdx = slot.capacity - 1
                        val col = lastIdx % slot.innerCols
                        val row = lastIdx / slot.innerCols
                        val scx = startBackdrop.left + startInnerPad + (col + 0.5f) * startSubW
                        val scy = startBackdrop.top + startInnerPad + (row + 0.5f) * startSubH
                        val startOverflowRect = RectF(
                            scx - startSubSize / 2f,
                            scy - startSubSize / 2f,
                            scx + startSubSize / 2f,
                            scy + startSubSize / 2f,
                        )
                        val tcx = targetBackdrop.left + innerPad + (col + 0.5f) * subCellW
                        val tcy = targetBackdrop.top + innerPad + (row + 0.5f) * subCellH
                        val targetOverflowRect = RectF(
                            tcx - subIconSize / 2f,
                            tcy - subIconSize / 2f,
                            tcx + subIconSize / 2f,
                            tcy + subIconSize / 2f,
                        )
                        sprites.add(
                            IconPullDownStageView.StageSprite(
                                target = IconPullDownStageView.StageTarget.NativeFolderTarget(
                                    nodeId = liveFolder?.nodeId ?: -1L,
                                    folderId = slot.id,
                                    title = slot.title,
                                ),
                                startRect = startOverflowRect,
                                targetRect = targetOverflowRect,
                                bitmap = null,
                                isOverflowBadge = true,
                                rowDelay = delay,
                            ),
                        )
                    }
                }
            }
        }

        // 可选底部 Dock 栏（默认关闭，开启时作为聚拢阵最底行参与飞落）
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
                    (dockY + fallbackCellH).toInt(),
                )
                val live = consumeBestNode(liveDock, app.title, expected)
                val startRect = IconPullDownStageView.iconGraphicRectFromCell(live?.bounds ?: expected)
                val targetRect = targetRectFor(idx, dockRow)
                sprites.add(
                    IconPullDownStageView.StageSprite(
                        target = IconPullDownStageView.StageTarget.AppTarget(app),
                        startRect = startRect,
                        targetRect = targetRect,
                        bitmap = repository.getCachedIcon(app),
                        rowDelay = 0f,
                    ),
                )
            }
        }

        return IconPullDownStageView.StagePlan(
            isOpenFolderMode = false,
            side = side,
            sprites = sprites,
            bigFolderBackdrops = backdrops,
            clusterBounds = metrics.bounds,
            hitCellStep = metrics.cellStep,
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
            val l = metrics.bounds.left + col * metrics.cellStep
            val t = metrics.bounds.top + row * metrics.cellStep
            val targetRect = RectF(l, t, l + metrics.iconSize, t + metrics.iconSize)
            val distFromBottom = (rows - 1 - row).coerceAtLeast(0)
            val delay = if (rows <= 1) 0f else (distFromBottom.toFloat() / (rows - 1).toFloat()) * 0.12f
            sprites.add(
                IconPullDownStageView.StageSprite(
                    target = IconPullDownStageView.StageTarget.AppTarget(app),
                    startRect = startRect,
                    targetRect = targetRect,
                    bitmap = repository.getCachedIcon(app),
                    rowDelay = delay,
                ),
            )
        }

        return IconPullDownStageView.StagePlan(
            isOpenFolderMode = true,
            side = side,
            sprites = sprites,
            bigFolderBackdrops = emptyList(),
            clusterBounds = metrics.bounds,
            hitCellStep = metrics.cellStep,
            showLabelBubble = showBubble,
        )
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
        // 若名称因系统本地化不同未命中，则按几何中心近邻匹配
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

    private fun consumeBigFolderChild(
        pool: MutableList<SystemServerHomeBridge.LiveNode>,
        folderTitle: String,
        appTitle: String,
        folderBounds: Rect,
    ): SystemServerHomeBridge.LiveNode? {
        val needle = appTitle.trim()
        for (i in pool.indices) {
            val candidate = pool[i]
            val insideFolder = folderBounds.contains(candidate.bounds.centerX(), candidate.bounds.centerY())
            val sameFolder = folderTitle.isNotBlank() && candidate.parentLabel.equals(folderTitle, ignoreCase = true)
            if ((insideFolder || sameFolder) && candidate.label.equals(needle, ignoreCase = true)) {
                return pool.removeAt(i)
            }
        }
        return null
    }

    // ==================== 窗口与图层生命周期 ====================

    private fun ensureView(): IconPullDownStageView {
        stageView?.let { return it }
        val view = IconPullDownStageView(
            context = context,
            callbacks = object : IconPullDownStageView.Callbacks {
                override fun onHoverTargetChanged(target: IconPullDownStageView.StageTarget?) {
                    if (target != null) performTickHaptic()
                }
            },
        )
        stageView = view
        return view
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
        val wm = windowManager ?: return
        val view = stageView ?: return
        if (!attached) return
        try {
            wm.removeViewImmediate(view)
        } catch (_: Throwable) {
            // ignore
        } finally {
            attached = false
        }
    }

    private fun restoreLauncherAlphaIfNeeded() {
        if (launcherHidden) {
            launcherHidden = false
            homeBridge.setLauncherAlpha(1f)
        }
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
        layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    private fun launchAppSafe(app: LauncherAppItem) {
        val launched = try {
            val intent = Intent.parseUri(app.intentUri, 0).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            try {
                val fallback = context.packageManager.getLaunchIntentForPackage(app.packageName)
                if (fallback != null) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(fallback)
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
            "icon_pulldown: launch app '${app.title}' (${app.packageName}) ok=$launched",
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
    }
}
