package com.mcxiaochen.hyperdusk.hook.systemui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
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
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min

/**
 * ColorOS 14 风格 120fps 全屏透明原位聚拢舞台视图。
 *
 * 彻底摒弃悬浮卡片与底部分页条：
 *  - 主屏态全屏 100% 透明，底层实时壁纸完整透出；
 *  - 每个图标 / 小文件夹 / 大文件夹（含内部直达子 App 与末格展开控件）均从其桌面真实 1px 原位 `startRect`
 *    独立飞出，在物理阻尼曲线与行间微错峰下聚拢至触发侧（左下 / 右下）拇指舒适区的紧凑裸图标阵；
 *  - 滑动选图标时提供 120fps 平滑弹簧放大（`1.34×`）、磁吸防断触命中与顶部防遮挡应用名胶囊；
 *  - 取消时所有图标沿原路弹簧飞回各自桌面 `startRect`，落位后由管理器无感恢复原生桌面图层。
 */
internal class IconPullDownStageView(
    context: Context,
    private val callbacks: Callbacks,
) : View(context) {

    interface Callbacks {
        fun onHoverTargetChanged(target: StageTarget?)
    }

    sealed interface StageTarget {
        val key: String
        val label: String

        data class AppTarget(val app: LauncherAppItem) : StageTarget {
            override val key: String get() = "app:${app.id}:${app.packageName}"
            override val label: String get() = app.title
        }

        data class NativeFolderTarget(
            val nodeId: Long,
            val folderId: Long,
            val title: String,
        ) : StageTarget {
            override val key: String get() = "folder:$folderId:$nodeId"
            override val label: String get() = "展开「$title」"
        }
    }

    internal data class StageSprite(
        val target: StageTarget,
        val startRect: RectF,
        val targetRect: RectF,
        val bitmap: Bitmap?,
        val previewBitmaps: List<Bitmap> = emptyList(),
        val isSmallFolder: Boolean = false,
        val isOverflowBadge: Boolean = false,
        val rowDelay: Float = 0f,
        var hoverScale: Float = 1f,
    )

    internal data class BigFolderBackdrop(
        val startRect: RectF,
        val targetRect: RectF,
        val rowDelay: Float = 0f,
    )

    internal data class StagePlan(
        val isOpenFolderMode: Boolean,
        val side: EdgePullDownStateMachine.Side,
        val sprites: List<StageSprite>,
        val bigFolderBackdrops: List<BigFolderBackdrop>,
        val clusterBounds: RectF,
        val hitCellStep: Float,
        val showLabelBubble: Boolean,
    )

    private var plan: StagePlan? = null
    private var hoveredTarget: StageTarget? = null
    private var progress: Float = 0f
    private var stageAlpha: Float = 1f
    private var mainAnimator: ValueAnimator? = null
    private var fadeAnimator: ValueAnimator? = null
    private var returning: Boolean = false

    private val density = resources.displayMetrics.density
    private val tempRect = RectF()
    private val clipPath = Path()

    private val folderScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
    }
    private val folderGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val folderGlassStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val hoverGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.75f * density
    }
    private val bubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val fallbackTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun startConvergence(stagePlan: StagePlan, onFirstFrameCommitted: () -> Unit) {
        mainAnimator?.cancel()
        fadeAnimator?.cancel()
        plan = stagePlan
        hoveredTarget = null
        returning = false
        progress = 0f
        stageAlpha = 1f
        applyThemeColors()
        invalidate()

        // 第 0 帧按桌面原位绘制提交后立即通知管理器隐去原生桌面 Surface，避免任何一帧闪烁或重影
        postOnAnimation {
            onFirstFrameCommitted()
            animateProgress(from = 0f, to = 1f, durationMs = ENTER_DURATION_MS, enter = true, onDone = null)
        }
    }

    fun updatePointer(rawX: Float, rawY: Float): StageTarget? {
        if (returning) return null
        val currentPlan = plan ?: return null
        val hit = findHitTarget(currentPlan, rawX, rawY)
        if (hit?.key != hoveredTarget?.key) {
            hoveredTarget = hit
            callbacks.onHoverTargetChanged(hit)
            postInvalidateOnAnimation()
        }
        return hit
    }

    fun currentHoveredTarget(): StageTarget? = hoveredTarget

    /** 取消或松手在空白区时，所有图标沿物理轨迹弹簧飞回桌面原位。 */
    fun animateReturnToDesktop(onReturned: () -> Unit) {
        returning = true
        hoveredTarget = null
        fadeAnimator?.cancel()
        animateProgress(
            from = progress,
            to = 0f,
            durationMs = RETURN_DURATION_MS,
            enter = false,
            onDone = onReturned,
        )
    }

    /** 启动应用或展开原生文件夹时快速柔和淡出舞台。 */
    fun animateQuickFadeOut(onDone: () -> Unit) {
        returning = true
        hoveredTarget = null
        mainAnimator?.cancel()
        fadeAnimator?.cancel()
        fadeAnimator = ValueAnimator.ofFloat(stageAlpha, 0f).apply {
            duration = QUICK_FADE_MS
            interpolator = RETURN_INTERPOLATOR
            addUpdateListener {
                stageAlpha = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onDone()
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = plan ?: return
        if (stageAlpha <= 0.01f || width <= 0 || height <= 0) return

        val saveLayerAlpha = (stageAlpha * 255f).toInt().coerceIn(0, 255)
        if (saveLayerAlpha < 255) {
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), saveLayerAlpha)
        }

        // 1. 仅在原生文件夹展开态叠加极轻柔和遮罩；主屏态保持 100% 纯净壁纸零遮罩
        if (p.isOpenFolderMode) {
            folderScrimPaint.alpha = (46f * progress).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), folderScrimPaint)
        }

        // 2. 大文件夹的毛玻璃圆角底框（从桌面原位同步缩放到聚拢区）
        for (backdrop in p.bigFolderBackdrops) {
            val t = resolveStaggeredT(progress, backdrop.rowDelay)
            lerpRect(backdrop.startRect, backdrop.targetRect, t, tempRect)
            val radius = (tempRect.height().coerceAtMost(tempRect.width())) * 0.22f
            canvas.drawRoundRect(tempRect, radius, radius, folderGlassPaint)
            canvas.drawRoundRect(tempRect, radius, radius, folderGlassStrokePaint)
        }

        // 3. 逐帧更新每个精灵的 120fps 悬停缩放，先画普通项、最后置顶画悬停项
        var hoveredSprite: StageSprite? = null
        var needsNextFrame = false
        for (sprite in p.sprites) {
            val isHovered = !returning && hoveredTarget != null && sprite.target.key == hoveredTarget?.key
            val targetScale = if (isHovered) HOVER_SCALE else 1f
            val delta = targetScale - sprite.hoverScale
            if (kotlin.math.abs(delta) > 0.004f) {
                sprite.hoverScale += delta * 0.34f
                needsNextFrame = true
            } else {
                sprite.hoverScale = targetScale
            }

            if (isHovered) {
                hoveredSprite = sprite
            } else {
                drawSprite(canvas, sprite, isHovered = false)
            }
        }
        if (hoveredSprite != null) {
            drawSprite(canvas, hoveredSprite, isHovered = true)
        }

        // 4. 聚拢阵上方防拇指遮挡的应用名胶囊
        val activeLabel = if (!returning) hoveredTarget?.label else null
        if (p.showLabelBubble && !activeLabel.isNullOrBlank() && progress > 0.45f) {
            val bubbleAlpha = ((progress - 0.45f) / 0.55f).coerceIn(0f, 1f)
            drawLabelBubble(canvas, p, activeLabel, bubbleAlpha)
        }

        if (saveLayerAlpha < 255) {
            canvas.restore()
        }

        if (needsNextFrame) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawSprite(canvas: Canvas, sprite: StageSprite, isHovered: Boolean) {
        val t = resolveStaggeredT(progress, sprite.rowDelay)
        lerpRect(sprite.startRect, sprite.targetRect, t, tempRect)
        val scale = sprite.hoverScale

        canvas.save()
        if (scale > 1.002f) {
            canvas.scale(scale, scale, tempRect.centerX(), tempRect.centerY())
        }
        if (isHovered) {
            val haloPad = 4f * density
            val haloRect = RectF(
                tempRect.left - haloPad,
                tempRect.top - haloPad,
                tempRect.right + haloPad,
                tempRect.bottom + haloPad,
            )
            val haloRadius = haloRect.width() * 0.27f
            canvas.drawRoundRect(haloRect, haloRadius, haloRadius, hoverGlowPaint)
        }

        when {
            sprite.isOverflowBadge -> drawOverflowExpandIcon(canvas, tempRect)
            sprite.isSmallFolder -> drawSmallFolderIcon(canvas, tempRect, sprite.previewBitmaps)
            else -> drawAppIcon(canvas, tempRect, sprite.bitmap, sprite.target.label)
        }
        canvas.restore()
    }

    private fun drawAppIcon(canvas: Canvas, rect: RectF, bmp: Bitmap?, label: String) {
        val radius = rect.width() * 0.24f
        if (bmp != null && !bmp.isRecycled) {
            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            canvas.drawBitmap(bmp, null, rect, iconPaint)
            canvas.restore()
        } else {
            canvas.drawRoundRect(rect, radius, radius, folderGlassPaint)
            val initial = label.firstOrNull()?.toString() ?: "?"
            fallbackTextPaint.textSize = (rect.width() * 0.38f).coerceIn(10f * density, 22f * density)
            val textY = rect.centerY() - (fallbackTextPaint.descent() + fallbackTextPaint.ascent()) / 2f
            canvas.drawText(initial, rect.centerX(), textY, fallbackTextPaint)
        }
    }

    private fun drawSmallFolderIcon(canvas: Canvas, rect: RectF, previews: List<Bitmap>) {
        val radius = rect.width() * 0.24f
        canvas.drawRoundRect(rect, radius, radius, folderGlassPaint)
        canvas.drawRoundRect(rect, radius, radius, folderGlassStrokePaint)
        val pad = rect.width() * 0.13f
        val gap = rect.width() * 0.07f
        val cellSize = (rect.width() - pad * 2f - gap) / 2f
        val subRect = RectF()
        for (i in 0 until min(4, previews.size)) {
            val col = i % 2
            val row = i / 2
            val l = rect.left + pad + col * (cellSize + gap)
            val t = rect.top + pad + row * (cellSize + gap)
            subRect.set(l, t, l + cellSize, t + cellSize)
            drawAppIcon(canvas, subRect, previews[i], "")
        }
    }

    private fun drawOverflowExpandIcon(canvas: Canvas, rect: RectF) {
        val radius = rect.width() * 0.26f
        canvas.drawRoundRect(rect, radius, radius, folderGlassPaint)
        val dotR = rect.width() * 0.11f
        val offset = rect.width() * 0.21f
        val cx = rect.centerX()
        val cy = rect.centerY()
        canvas.drawCircle(cx - offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx - offset, cy + offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy + offset, dotR, dotPaint)
    }

    private fun drawLabelBubble(canvas: Canvas, p: StagePlan, label: String, alphaFactor: Float) {
        val textW = bubbleTextPaint.measureText(label)
        val hPad = 16f * density
        val bubbleH = 34f * density
        val bubbleW = (textW + hPad * 2f).coerceIn(68f * density, width - 32f * density)
        val bottom = (p.clusterBounds.top - 16f * density).coerceAtLeast(88f * density)
        val top = bottom - bubbleH
        val cx = p.clusterBounds.centerX().coerceIn(
            bubbleW / 2f + 16f * density,
            width - bubbleW / 2f - 16f * density,
        )
        val rect = RectF(cx - bubbleW / 2f, top, cx + bubbleW / 2f, bottom)

        val prevBgAlpha = bubbleBgPaint.alpha
        val prevTextAlpha = bubbleTextPaint.alpha
        val prevStrokeAlpha = bubbleStrokePaint.alpha
        bubbleBgPaint.alpha = (prevBgAlpha * alphaFactor).toInt()
        bubbleTextPaint.alpha = (prevTextAlpha * alphaFactor).toInt()
        bubbleStrokePaint.alpha = (prevStrokeAlpha * alphaFactor).toInt()

        canvas.drawRoundRect(rect, bubbleH / 2f, bubbleH / 2f, bubbleBgPaint)
        canvas.drawRoundRect(rect, bubbleH / 2f, bubbleH / 2f, bubbleStrokePaint)
        val textY = rect.centerY() - (bubbleTextPaint.descent() + bubbleTextPaint.ascent()) / 2f
        canvas.drawText(label, cx, textY, bubbleTextPaint)

        bubbleBgPaint.alpha = prevBgAlpha
        bubbleTextPaint.alpha = prevTextAlpha
        bubbleStrokePaint.alpha = prevStrokeAlpha
    }

    private fun findHitTarget(p: StagePlan, x: Float, y: Float): StageTarget? {
        // 1. 优先精确命中精灵目标区
        for (sprite in p.sprites) {
            if (sprite.targetRect.contains(x, y)) {
                return sprite.target
            }
        }
        // 2. 聚拢区域内部提供磁吸缝隙容错，避免手指在图标 8~10dp 间距中滑过时闪烁失焦
        val pad = 12f * density
        if (x < p.clusterBounds.left - pad ||
            x > p.clusterBounds.right + pad ||
            y < p.clusterBounds.top - pad ||
            y > p.clusterBounds.bottom + pad
        ) {
            return null
        }
        var nearest: StageSprite? = null
        var bestDist = p.hitCellStep * 0.65f
        for (sprite in p.sprites) {
            val d = hypot((x - sprite.targetRect.centerX()).toDouble(), (y - sprite.targetRect.centerY()).toDouble()).toFloat()
            if (d < bestDist) {
                bestDist = d
                nearest = sprite
            }
        }
        return nearest?.target
    }

    private fun resolveStaggeredT(rawProgress: Float, delay: Float): Float {
        if (delay <= 0.001f) return rawProgress.coerceIn(0f, 1f)
        return ((rawProgress - delay) / (1f - delay)).coerceIn(0f, 1f)
    }

    private fun lerpRect(a: RectF, b: RectF, t: Float, out: RectF) {
        out.set(
            a.left + (b.left - a.left) * t,
            a.top + (b.top - a.top) * t,
            a.right + (b.right - a.right) * t,
            a.bottom + (b.bottom - a.bottom) * t,
        )
    }

    private fun animateProgress(
        from: Float,
        to: Float,
        durationMs: Long,
        enter: Boolean,
        onDone: (() -> Unit)?,
    ) {
        mainAnimator?.cancel()
        mainAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            interpolator = if (enter) ENTER_INTERPOLATOR else RETURN_INTERPOLATOR
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            if (onDone != null) {
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false

                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (!cancelled) onDone()
                    }
                })
            }
            start()
        }
    }

    private fun applyThemeColors() {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (night) {
            folderGlassPaint.color = Color.argb(92, 42, 46, 56)
            folderGlassStrokePaint.color = Color.argb(56, 255, 255, 255)
            hoverGlowPaint.color = Color.argb(72, 255, 255, 255)
            bubbleBgPaint.color = Color.argb(235, 32, 35, 44)
            bubbleStrokePaint.color = Color.argb(48, 255, 255, 255)
            bubbleTextPaint.color = Color.WHITE
            fallbackTextPaint.color = Color.WHITE
            dotPaint.color = Color.argb(220, 255, 255, 255)
        } else {
            folderGlassPaint.color = Color.argb(106, 255, 255, 255)
            folderGlassStrokePaint.color = Color.argb(72, 255, 255, 255)
            hoverGlowPaint.color = Color.argb(84, 255, 255, 255)
            bubbleBgPaint.color = Color.argb(242, 252, 253, 255)
            bubbleStrokePaint.color = Color.argb(28, 0, 0, 0)
            bubbleTextPaint.color = Color.rgb(22, 24, 30)
            fallbackTextPaint.color = Color.rgb(32, 36, 44)
            dotPaint.color = Color.argb(200, 44, 50, 62)
        }
    }

    companion object {
        private const val ENTER_DURATION_MS = 250L
        private const val RETURN_DURATION_MS = 220L
        private const val QUICK_FADE_MS = 130L
        private const val HOVER_SCALE = 1.34f

        private val ENTER_INTERPOLATOR = PathInterpolator(0.18f, 0.90f, 0.22f, 1.0f)
        private val RETURN_INTERPOLATOR = PathInterpolator(0.22f, 0.85f, 0.30f, 1.0f)

        /**
         * 依据真机截屏标定：HyperOS 标准图标格 `274×288` 中实际图标方形绘区宽占比 `0.712f`、
         * 顶部偏移占比 `0.059f`（1px 级别无重影衔接）。
         */
        fun iconGraphicRectFromCell(cellBounds: android.graphics.Rect): RectF {
            val cw = cellBounds.width().toFloat().coerceAtLeast(1f)
            val ch = cellBounds.height().toFloat().coerceAtLeast(1f)
            val size = min(cw * 0.712f, ch * 0.72f)
            val cx = cellBounds.exactCenterX()
            val top = cellBounds.top + ch * 0.059f
            return RectF(cx - size / 2f, top, cx + size / 2f, top + size)
        }

        /** 计算大文件夹在原位上的毛玻璃圆角框（剔除下方标题行区域）。 */
        fun bigFolderBackdropRectFromCell(cellBounds: android.graphics.Rect): RectF {
            val cw = cellBounds.width().toFloat().coerceAtLeast(1f)
            val ch = cellBounds.height().toFloat().coerceAtLeast(1f)
            val padX = cw * 0.072f
            val padTop = ch * 0.055f
            val padBottom = (ch * 0.24f).coerceAtMost(80f)
            return RectF(
                cellBounds.left + padX,
                cellBounds.top + padTop,
                cellBounds.right - padX,
                (cellBounds.bottom - padBottom).coerceAtLeast(cellBounds.top + padTop + 40f),
            )
        }

        /** 计算指定列数与行数下的 ColorOS 14 紧凑聚拢布局几何参数。 */
        fun computeClusterMetrics(
            screenW: Float,
            screenH: Float,
            density: Float,
            side: EdgePullDownStateMachine.Side,
            cols: Int,
            rows: Int,
        ): ClusterMetrics {
            val safeCols = cols.coerceIn(1, 5)
            val safeRows = rows.coerceIn(1, 7)
            val sideMargin = 16f * density
            val bottomMargin = 62f * density
            val maxClusterW = min(screenW * 0.58f, 242f * density)
            val maxClusterH = screenH * 0.46f

            var gap = 10f * density
            var iconSize = ((maxClusterW - (safeCols - 1) * gap) / safeCols).coerceIn(38f * density, 52f * density)
            val naturalH = safeRows * iconSize + (safeRows - 1) * gap
            if (naturalH > maxClusterH) {
                val scale = maxClusterH / naturalH
                iconSize *= scale
                gap *= scale
            }
            val clusterW = safeCols * iconSize + (safeCols - 1) * gap
            val clusterH = safeRows * iconSize + (safeRows - 1) * gap
            val left = if (side == EdgePullDownStateMachine.Side.RIGHT) {
                screenW - sideMargin - clusterW
            } else {
                sideMargin
            }
            val top = screenH - bottomMargin - clusterH
            return ClusterMetrics(
                bounds = RectF(left, top, left + clusterW, top + clusterH),
                iconSize = iconSize,
                gap = gap,
                cellStep = iconSize + gap,
            )
        }

        fun rowsForCount(count: Int, cols: Int): Int =
            ceil(count / cols.coerceAtLeast(1).toFloat()).toInt().coerceAtLeast(1)
    }

    internal data class ClusterMetrics(
        val bounds: RectF,
        val iconSize: Float,
        val gap: Float,
        val cellStep: Float,
    )
}
