package com.mcxiaochen.hyperdusk.hook.systemui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.ceil
import kotlin.math.min

/**
 * 120fps 单 Canvas 镜像收敛浮层视图（Phase 4）。
 *
 * 特性：
 *  - 左/右侧触发自动贴靠左下/右下拇指舒适区；
 *  - 保持主屏相对网格，原生呈现普通 App、1×1 小文件夹（2×2 预览）、2×2 / 2×1 大文件夹
 *    （直达子 App 格 + 超限时末位四点展开控件）；
 *  - 顶部防遮挡应用名胶囊气泡 + 1.32× 悬停放大高亮 + 底部极简页码切换条；
 *  - 选中文件夹或大文件夹末位展开格松手后，原地平滑切换为文件夹内全部 App 的单手网格。
 */
internal class IconPullDownOverlayView(
    context: Context,
    private val repository: LauncherLayoutRepository,
    private val callbacks: Callbacks,
) : View(context) {

    interface Callbacks {
        fun onHoverTargetChanged(target: HitTarget?)
        fun onLaunchApp(app: LauncherAppItem)
        fun onSwitchPage(pageIndex: Int)
        fun onDismissRequested()
    }

    sealed interface HitTarget {
        val key: String
        val label: String

        data class AppTarget(val app: LauncherAppItem) : HitTarget {
            override val key: String get() = "app:${app.id}"
            override val label: String get() = app.title
        }

        data class ExpandFolderTarget(
            val folderId: Long,
            val title: String,
            val children: List<LauncherAppItem>,
        ) : HitTarget {
            override val key: String get() = "folder:$folderId"
            override val label: String get() = "展开「$title」"
        }

        data class PageTabTarget(val pageIndex: Int) : HitTarget {
            override val key: String get() = "page:$pageIndex"
            override val label: String get() = "第 ${pageIndex + 1} 屏"
        }
    }

    private data class HitBox(
        val rect: RectF,
        val target: HitTarget,
        val bitmap: Bitmap?,
        val previewBitmaps: List<Bitmap> = emptyList(),
        val isOverflowBadge: Boolean = false,
        val isSmallFolder: Boolean = false,
    )

    private data class BigFolderFrame(
        val rect: RectF,
    )

    private var side: EdgePullDownStateMachine.Side = EdgePullDownStateMachine.Side.RIGHT
    private var snapshot: LauncherSnapshot = LauncherSnapshot.EMPTY
    private var currentPageIndex: Int = 0
    private var includeDock: Boolean = false
    private var showLabelBubble: Boolean = true

    // 非空时处于「文件夹展开模式」（浮层内单手直开文件夹全部 App）
    private var expandedFolderTitle: String? = null
    private var expandedFolderApps: List<LauncherAppItem>? = null
    private var interactiveMode: Boolean = false

    private val hitBoxes = ArrayList<HitBox>(64)
    private val bigFolderFrames = ArrayList<BigFolderFrame>(8)
    private val cardRect = RectF()
    private val tempRect = RectF()
    private val clipPath = Path()

    private var hoveredTarget: HitTarget? = null
    private var animProgress: Float = 0f
    private var animator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val subCardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun showForGesture(
        triggerSide: EdgePullDownStateMachine.Side,
        data: LauncherSnapshot,
        pageIndex: Int,
        includeDockBar: Boolean,
        showBubble: Boolean,
    ) {
        side = triggerSide
        snapshot = data
        currentPageIndex = pageIndex.coerceIn(0, (data.pages.size - 1).coerceAtLeast(0))
        includeDock = includeDockBar
        showLabelBubble = showBubble
        expandedFolderTitle = null
        expandedFolderApps = null
        interactiveMode = false
        hoveredTarget = null
        applyThemeColors()
        rebuildLayout()
        startProgressAnim(0f, 1f, enter = true)
    }

    fun refreshData(data: LauncherSnapshot) {
        snapshot = data
        if (expandedFolderApps == null) {
            currentPageIndex = currentPageIndex.coerceIn(0, (data.pages.size - 1).coerceAtLeast(0))
        }
        rebuildLayout()
        invalidate()
    }

    fun switchToPage(pageIndex: Int) {
        if (snapshot.pages.isEmpty()) return
        val clamped = pageIndex.coerceIn(0, snapshot.pages.size - 1)
        if (clamped == currentPageIndex && expandedFolderApps == null) return
        currentPageIndex = clamped
        expandedFolderTitle = null
        expandedFolderApps = null
        hoveredTarget = null
        rebuildLayout()
        invalidate()
    }

    fun enterExpandedFolder(title: String, children: List<LauncherAppItem>) {
        expandedFolderTitle = title
        expandedFolderApps = children
        interactiveMode = true
        hoveredTarget = null
        rebuildLayout()
        startProgressAnim(0.65f, 1f, enter = true)
    }

    fun updatePointer(rawX: Float, rawY: Float): HitTarget? {
        val hit = findHitTarget(rawX, rawY)
        if (hit?.key != hoveredTarget?.key) {
            hoveredTarget = hit
            callbacks.onHoverTargetChanged(hit)
            if (hit is HitTarget.PageTabTarget && hit.pageIndex != currentPageIndex) {
                switchToPage(hit.pageIndex)
                callbacks.onSwitchPage(hit.pageIndex)
            }
            invalidate()
        }
        return hit
    }

    fun currentHoveredTarget(): HitTarget? = hoveredTarget

    fun animateDismiss(onDone: () -> Unit) {
        hoveredTarget = null
        startProgressAnim(animProgress, 0f, enter = false, onEnd = onDone)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactiveMode) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                updatePointer(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val target = updatePointer(event.x, event.y)
                when (target) {
                    is HitTarget.AppTarget -> callbacks.onLaunchApp(target.app)
                    is HitTarget.PageTabTarget -> {
                        switchToPage(target.pageIndex)
                        callbacks.onSwitchPage(target.pageIndex)
                    }
                    else -> {
                        if (!cardRect.contains(event.x, event.y)) {
                            callbacks.onDismissRequested()
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                hoveredTarget = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (animProgress <= 0.01f || width <= 0 || height <= 0) return

        // 1. 背景柔和压暗
        scrimPaint.alpha = (92 * animProgress).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

        val pivotX = if (side == EdgePullDownStateMachine.Side.RIGHT) cardRect.right else cardRect.left
        val pivotY = cardRect.bottom
        val scale = 0.84f + 0.16f * animProgress

        canvas.save()
        canvas.scale(scale, scale, pivotX, pivotY)

        // 2. 主收敛圆角卡片
        val cardRadius = 24f * density
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardPaint)
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardStrokePaint)

        // 3. 展开文件夹标题栏
        val folderHeader = expandedFolderTitle
        if (folderHeader != null) {
            val headerY = cardRect.top + 22f * density
            canvas.drawText(folderHeader, cardRect.centerX(), headerY, bubbleTextPaint)
        }

        // 4. 大文件夹背景框
        val bigFolderRadius = 14f * density
        for (frame in bigFolderFrames) {
            canvas.drawRoundRect(frame.rect, bigFolderRadius, bigFolderRadius, subCardPaint)
        }

        // 5. 先绘制未悬停条目，再绘制悬停条目（确保 1.32x 放大项置顶不被遮挡）
        var hoveredBox: HitBox? = null
        for (box in hitBoxes) {
            if (hoveredTarget != null && box.target.key == hoveredTarget?.key) {
                hoveredBox = box
            } else {
                drawHitBox(canvas, box, isHovered = false)
            }
        }
        if (hoveredBox != null) {
            drawHitBox(canvas, hoveredBox, isHovered = true)
        }

        // 6. 卡片上方防拇指遮挡的应用名胶囊气泡
        val activeLabel = hoveredTarget?.label
        if (showLabelBubble && !activeLabel.isNullOrBlank()) {
            drawLabelBubble(canvas, activeLabel)
        }

        canvas.restore()
    }

    private fun drawHitBox(canvas: Canvas, box: HitBox, isHovered: Boolean) {
        if (box.target is HitTarget.PageTabTarget) {
            val isSelected = box.target.pageIndex == currentPageIndex && expandedFolderApps == null
            val paint = if (isHovered || isSelected) highlightPaint else subCardPaint
            val radius = box.rect.height() / 2f
            canvas.drawRoundRect(box.rect, radius, radius, paint)
            val textY = box.rect.centerY() - (subTextPaint.descent() + subTextPaint.ascent()) / 2f
            canvas.drawText("${box.target.pageIndex + 1}", box.rect.centerX(), textY, subTextPaint)
            return
        }

        val scale = if (isHovered) 1.32f else 1.0f
        canvas.save()
        if (isHovered) {
            canvas.scale(scale, scale, box.rect.centerX(), box.rect.centerY())
            val pad = 4f * density
            tempRect.set(box.rect.left - pad, box.rect.top - pad, box.rect.right + pad, box.rect.bottom + pad)
            canvas.drawRoundRect(tempRect, 14f * density, 14f * density, highlightPaint)
        }

        when {
            box.isOverflowBadge -> drawOverflowExpandIcon(canvas, box.rect)
            box.isSmallFolder -> drawSmallFolderIcon(canvas, box.rect, box.previewBitmaps)
            else -> drawAppIcon(canvas, box.rect, box.bitmap, box.target.label)
        }
        canvas.restore()
    }

    private fun drawAppIcon(canvas: Canvas, rect: RectF, bmp: Bitmap?, label: String) {
        val radius = rect.width() * 0.24f
        if (bmp != null) {
            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            canvas.drawBitmap(bmp, null, rect, iconPaint)
            canvas.restore()
        } else {
            canvas.drawRoundRect(rect, radius, radius, subCardPaint)
            val initial = label.firstOrNull()?.toString() ?: "?"
            val textY = rect.centerY() - (subTextPaint.descent() + subTextPaint.ascent()) / 2f
            canvas.drawText(initial, rect.centerX(), textY, subTextPaint)
        }
    }

    private fun drawSmallFolderIcon(canvas: Canvas, rect: RectF, previews: List<Bitmap>) {
        val radius = rect.width() * 0.24f
        canvas.drawRoundRect(rect, radius, radius, subCardPaint)
        val pad = rect.width() * 0.12f
        val gap = rect.width() * 0.06f
        val cellSize = (rect.width() - pad * 2f - gap) / 2f
        for (i in 0 until min(4, previews.size)) {
            val col = i % 2
            val row = i / 2
            val l = rect.left + pad + col * (cellSize + gap)
            val t = rect.top + pad + row * (cellSize + gap)
            tempRect.set(l, t, l + cellSize, t + cellSize)
            drawAppIcon(canvas, tempRect, previews[i], "")
        }
    }

    private fun drawOverflowExpandIcon(canvas: Canvas, rect: RectF) {
        val radius = rect.width() * 0.28f
        canvas.drawRoundRect(rect, radius, radius, subCardPaint)
        val dotR = rect.width() * 0.11f
        val offset = rect.width() * 0.21f
        val cx = rect.centerX()
        val cy = rect.centerY()
        canvas.drawCircle(cx - offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx - offset, cy + offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy + offset, dotR, dotPaint)
    }

    private fun drawLabelBubble(canvas: Canvas, label: String) {
        val textW = bubbleTextPaint.measureText(label)
        val hPad = 16f * density
        val bubbleH = 34f * density
        val bubbleW = (textW + hPad * 2f).coerceAtLeast(64f * density)
        val bottom = cardRect.top - 12f * density
        val top = bottom - bubbleH
        val cx = cardRect.centerX()
        tempRect.set(cx - bubbleW / 2f, top, cx + bubbleW / 2f, bottom)
        canvas.drawRoundRect(tempRect, bubbleH / 2f, bubbleH / 2f, bubbleBgPaint)
        val textY = tempRect.centerY() - (bubbleTextPaint.descent() + bubbleTextPaint.ascent()) / 2f
        canvas.drawText(label, cx, textY, bubbleTextPaint)
    }

    private fun findHitTarget(x: Float, y: Float): HitTarget? {
        for (box in hitBoxes) {
            if (box.rect.contains(x, y)) return box.target
        }
        return null
    }

    private fun rebuildLayout() {
        hitBoxes.clear()
        bigFolderFrames.clear()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val marginH = 16f * density
        val marginBottom = 42f * density
        val cardW = (w * 0.62f).coerceAtLeast(220f * density)
        val cardH = (h * 0.48f).coerceAtLeast(300f * density)
        val left = if (side == EdgePullDownStateMachine.Side.RIGHT) w - marginH - cardW else marginH
        val top = h - marginBottom - cardH
        cardRect.set(left, top, left + cardW, top + cardH)

        val folderApps = expandedFolderApps
        if (folderApps != null) {
            buildExpandedFolderLayout(folderApps)
            return
        }

        val page = snapshot.pages.getOrNull(currentPageIndex) ?: return
        val padH = 14f * density
        val padTop = 14f * density
        val pageBarH = if (snapshot.pages.size > 1) 30f * density else 0f
        val padBottom = 12f * density + pageBarH

        val dockExtraRow = if (includeDock && snapshot.dockApps.isNotEmpty()) 1 else 0
        val totalCols = page.cols.coerceAtLeast(4)
        val totalRows = (page.rows.coerceAtLeast(6) + dockExtraRow)

        val gridLeft = cardRect.left + padH
        val gridTop = cardRect.top + padTop
        val gridW = cardRect.width() - padH * 2f
        val gridH = cardRect.height() - padTop - padBottom
        val cellW = gridW / totalCols
        val cellH = gridH / totalRows
        val iconSize = min(cellW, cellH) * 0.78f

        for (slot in page.slots) {
            when (slot) {
                is LauncherSlot.AppSlot -> {
                    val cx = gridLeft + (slot.cellX + 0.5f) * cellW
                    val cy = gridTop + (slot.cellY + 0.5f) * cellH
                    val r = RectF(cx - iconSize / 2f, cy - iconSize / 2f, cx + iconSize / 2f, cy + iconSize / 2f)
                    hitBoxes.add(
                        HitBox(
                            rect = r,
                            target = HitTarget.AppTarget(slot.app),
                            bitmap = repository.getCachedIcon(slot.app),
                        ),
                    )
                }

                is LauncherSlot.SmallFolderSlot -> {
                    val cx = gridLeft + (slot.cellX + 0.5f) * cellW
                    val cy = gridTop + (slot.cellY + 0.5f) * cellH
                    val r = RectF(cx - iconSize / 2f, cy - iconSize / 2f, cx + iconSize / 2f, cy + iconSize / 2f)
                    val previews = slot.children.take(4).mapNotNull { repository.getCachedIcon(it) }
                    hitBoxes.add(
                        HitBox(
                            rect = r,
                            target = HitTarget.ExpandFolderTarget(slot.id, slot.title, slot.children),
                            bitmap = null,
                            previewBitmaps = previews,
                            isSmallFolder = true,
                        ),
                    )
                }

                is LauncherSlot.BigFolderSlot -> {
                    val fPad = 4f * density
                    val fRect = RectF(
                        gridLeft + slot.cellX * cellW + fPad,
                        gridTop + slot.cellY * cellH + fPad,
                        gridLeft + (slot.cellX + slot.spanX) * cellW - fPad,
                        gridTop + (slot.cellY + slot.spanY) * cellH - fPad,
                    )
                    bigFolderFrames.add(BigFolderFrame(fRect))

                    val innerPad = 5f * density
                    val innerW = fRect.width() - innerPad * 2f
                    val innerH = fRect.height() - innerPad * 2f
                    val subCellW = innerW / slot.innerCols
                    val subCellH = innerH / slot.innerRows
                    val subIconSize = min(subCellW, subCellH) * 0.80f

                    val direct = slot.directApps
                    for (i in direct.indices) {
                        val col = i % slot.innerCols
                        val row = i / slot.innerCols
                        val cx = fRect.left + innerPad + (col + 0.5f) * subCellW
                        val cy = fRect.top + innerPad + (row + 0.5f) * subCellH
                        val r = RectF(
                            cx - subIconSize / 2f,
                            cy - subIconSize / 2f,
                            cx + subIconSize / 2f,
                            cy + subIconSize / 2f,
                        )
                        val app = direct[i]
                        hitBoxes.add(
                            HitBox(
                                rect = r,
                                target = HitTarget.AppTarget(app),
                                bitmap = repository.getCachedIcon(app),
                            ),
                        )
                    }

                    if (slot.hasOverflowExpandCell) {
                        val lastIdx = slot.capacity - 1
                        val col = lastIdx % slot.innerCols
                        val row = lastIdx / slot.innerCols
                        val cx = fRect.left + innerPad + (col + 0.5f) * subCellW
                        val cy = fRect.top + innerPad + (row + 0.5f) * subCellH
                        val r = RectF(
                            cx - subIconSize / 2f,
                            cy - subIconSize / 2f,
                            cx + subIconSize / 2f,
                            cy + subIconSize / 2f,
                        )
                        hitBoxes.add(
                            HitBox(
                                rect = r,
                                target = HitTarget.ExpandFolderTarget(slot.id, slot.title, slot.children),
                                bitmap = null,
                                isOverflowBadge = true,
                            ),
                        )
                    }
                }
            }
        }

        // 可选 Dock 栏
        if (dockExtraRow == 1) {
            val dockRowY = totalRows - 1
            val dockCount = snapshot.dockApps.size.coerceAtLeast(1)
            val dockCellW = gridW / dockCount
            val dockIconSize = min(dockCellW, cellH) * 0.78f
            snapshot.dockApps.forEachIndexed { idx, app ->
                val cx = gridLeft + (idx + 0.5f) * dockCellW
                val cy = gridTop + (dockRowY + 0.5f) * cellH
                val r = RectF(
                    cx - dockIconSize / 2f,
                    cy - dockIconSize / 2f,
                    cx + dockIconSize / 2f,
                    cy + dockIconSize / 2f,
                )
                hitBoxes.add(
                    HitBox(
                        rect = r,
                        target = HitTarget.AppTarget(app),
                        bitmap = repository.getCachedIcon(app),
                    ),
                )
            }
        }

        // 底部页码切换条
        if (snapshot.pages.size > 1) {
            val tabCount = snapshot.pages.size
            val tabW = 28f * density
            val tabH = 22f * density
            val gap = 8f * density
            val totalW = tabCount * tabW + (tabCount - 1) * gap
            val startX = cardRect.centerX() - totalW / 2f
            val tabTop = cardRect.bottom - 10f * density - tabH
            for (i in 0 until tabCount) {
                val l = startX + i * (tabW + gap)
                hitBoxes.add(
                    HitBox(
                        rect = RectF(l, tabTop, l + tabW, tabTop + tabH),
                        target = HitTarget.PageTabTarget(i),
                        bitmap = null,
                    ),
                )
            }
        }
    }

    private fun buildExpandedFolderLayout(apps: List<LauncherAppItem>) {
        val padH = 14f * density
        val headerH = 34f * density
        val padBottom = 14f * density
        val cols = 4
        val rows = ceil(apps.size / cols.toFloat()).toInt().coerceIn(2, 6)
        val gridLeft = cardRect.left + padH
        val gridTop = cardRect.top + headerH
        val gridW = cardRect.width() - padH * 2f
        val gridH = cardRect.height() - headerH - padBottom
        val cellW = gridW / cols
        val cellH = gridH / rows
        val iconSize = min(cellW, cellH) * 0.76f

        apps.take(cols * rows).forEachIndexed { idx, app ->
            val col = idx % cols
            val row = idx / cols
            val cx = gridLeft + (col + 0.5f) * cellW
            val cy = gridTop + (row + 0.5f) * cellH
            val r = RectF(cx - iconSize / 2f, cy - iconSize / 2f, cx + iconSize / 2f, cy + iconSize / 2f)
            hitBoxes.add(
                HitBox(
                    rect = r,
                    target = HitTarget.AppTarget(app),
                    bitmap = repository.getCachedIcon(app),
                ),
            )
        }
    }

    private fun applyThemeColors() {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        scrimPaint.color = Color.BLACK
        if (night) {
            cardPaint.color = Color.argb(232, 28, 30, 36)
            cardStrokePaint.color = Color.argb(50, 255, 255, 255)
            subCardPaint.color = Color.argb(38, 255, 255, 255)
            highlightPaint.color = Color.argb(88, 120, 175, 255)
            bubbleBgPaint.color = Color.argb(242, 40, 44, 54)
            bubbleTextPaint.color = Color.WHITE
            subTextPaint.color = Color.argb(220, 255, 255, 255)
            dotPaint.color = Color.argb(210, 255, 255, 255)
        } else {
            cardPaint.color = Color.argb(236, 248, 249, 252)
            cardStrokePaint.color = Color.argb(36, 0, 0, 0)
            subCardPaint.color = Color.argb(24, 0, 0, 0)
            highlightPaint.color = Color.argb(72, 46, 125, 255)
            bubbleBgPaint.color = Color.argb(246, 255, 255, 255)
            bubbleTextPaint.color = Color.rgb(24, 26, 32)
            subTextPaint.color = Color.argb(210, 32, 36, 44)
            dotPaint.color = Color.argb(190, 48, 54, 66)
        }
    }

    private fun startProgressAnim(from: Float, to: Float, enter: Boolean, onEnd: (() -> Unit)? = null) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(from, to).apply {
            duration = if (enter) 210L else 140L
            interpolator = if (enter) OvershootInterpolator(0.75f) else DecelerateInterpolator()
            addUpdateListener {
                animProgress = it.animatedValue as Float
                invalidate()
            }
            if (onEnd != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        onEnd()
                    }
                })
            }
            start()
        }
    }
}
