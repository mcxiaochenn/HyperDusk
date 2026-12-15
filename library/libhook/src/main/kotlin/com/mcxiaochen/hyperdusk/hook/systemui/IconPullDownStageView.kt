package com.mcxiaochen.hyperdusk.hook.systemui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min

/**
 * ColorOS 14 交互 + HyperOS 4 流光美学的 120fps 物理弹簧聚拢舞台视图。
 *
 * 核心特性：
 *  - **120fps 连续物理弹簧引擎（RK4 步进）**：无固定时长跳变，随时可打断、可 1:1 跟手回退并继承释放速度；
 *  - **跨图层柔和融合**：在 `progress ∈ [0, 0.24]` 区间与底层 `com.miui.home` `SurfaceControl` 透明度连续联动，
 *    让小组件、图标文字与 Dock 无缝淡入淡出，彻底消除回弹割裂感；
 *  - **HyperOS 4 原生美学**：直接渲染 `IconCustomizer` 主题图标 + G2 连续超椭圆曲线 + 流光毛玻璃文件夹
 *    （1×1 小文件夹采用 3×3 最多 9 格微缩阵；大文件夹超限末格渲染 2×2 真实子应用缩略预览）。
 */
internal class IconPullDownStageView(
    context: Context,
    private val callbacks: Callbacks,
) : View(context) {

    interface Callbacks {
        fun onHoverTargetChanged(target: StageTarget?)
        fun onLauncherAlphaRequested(alpha: Float)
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
        val icon: LauncherLayoutRepository.StyledIcon?,
        val previewIcons: List<LauncherLayoutRepository.StyledIcon> = emptyList(),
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

    private enum class MotionMode { IDLE, CONVERGING, PULLBACK_DIRECT, RETURNING, QUICK_FADE }

    private var plan: StagePlan? = null
    private var hoveredTarget: StageTarget? = null
    private var motionMode: MotionMode = MotionMode.IDLE
    private var progress: Float = 0f
    private var progressVelocity: Float = 0f
    private var quickFadeAlpha: Float = 1f
    private var lastStepNs: Long = 0L
    private var onReturnFinished: (() -> Unit)? = null
    private var onQuickFadeFinished: (() -> Unit)? = null
    private var isNightTheme: Boolean = false

    private val density = resources.displayMetrics.density
    private val tempRect = RectF()
    private val subTempRect = RectF()
    private val squirclePath = Path()
    private val clipPath = Path()

    private val folderScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
    }
    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
    }
    private val glassShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 0, 0, 0)
    }
    private val hoverHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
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
        plan = stagePlan
        hoveredTarget = null
        motionMode = MotionMode.CONVERGING
        progress = 0f
        progressVelocity = 1.2f
        quickFadeAlpha = 1f
        onReturnFinished = null
        onQuickFadeFinished = null
        lastStepNs = SystemClock.elapsedRealtimeNanos()
        applyThemeColors()
        invalidate()

        // 第 0 帧按桌面 1px 原位提交后立刻切入物理弹簧飞落与桌面平滑淡出
        postOnAnimation {
            if (plan === stagePlan && motionMode == MotionMode.CONVERGING) {
                onFirstFrameCommitted()
                lastStepNs = SystemClock.elapsedRealtimeNanos()
                postInvalidateOnAnimation()
            }
        }
    }

    /** 进入或更新 1:1 跟手回退态（`p: 1f → 0f`），随时可打断。 */
    fun setDirectPullbackProgress(p: Float, velocityHint: Float) {
        if (motionMode == MotionMode.QUICK_FADE || motionMode == MotionMode.IDLE) return
        motionMode = MotionMode.PULLBACK_DIRECT
        progress = p.coerceIn(0f, 1f)
        progressVelocity = velocityHint
        if (hoveredTarget != null) {
            hoveredTarget = null
            callbacks.onHoverTargetChanged(null)
        }
        emitCrossfadeLauncherAlpha()
        postInvalidateOnAnimation()
    }

    /** 回退中途用户改主意重新上滑/内滑，从当前屏幕实时位置与速度无缝弹回聚拢态。 */
    fun resumeConvergence() {
        if (motionMode == MotionMode.CONVERGING || motionMode == MotionMode.QUICK_FADE) return
        motionMode = MotionMode.CONVERGING
        onReturnFinished = null
        lastStepNs = SystemClock.elapsedRealtimeNanos()
        postInvalidateOnAnimation()
    }

    /** 继承手指释放瞬间的归一化速度 `initialVelocity`（负数表示向原位归回），临界阻尼弹簧平滑归位。 */
    fun releaseToReturn(initialVelocity: Float, onReturned: () -> Unit) {
        if (motionMode == MotionMode.QUICK_FADE) return
        hoveredTarget = null
        motionMode = MotionMode.RETURNING
        // 继承手指速度，同时保证即使静止松手也有干脆的归位动能
        progressVelocity = if (initialVelocity < -0.5f) {
            initialVelocity.coerceIn(-16f, -0.5f)
        } else {
            min(progressVelocity, -0.8f)
        }
        onReturnFinished = onReturned
        lastStepNs = SystemClock.elapsedRealtimeNanos()
        postInvalidateOnAnimation()
    }

    /** 命中 App 启动时快速柔和淡出舞台。 */
    fun animateQuickFadeOut(onDone: () -> Unit) {
        hoveredTarget = null
        motionMode = MotionMode.QUICK_FADE
        onQuickFadeFinished = onDone
        lastStepNs = SystemClock.elapsedRealtimeNanos()
        postInvalidateOnAnimation()
    }

    fun currentProgress(): Float = progress

    fun isInDirectPullback(): Boolean = motionMode == MotionMode.PULLBACK_DIRECT

    fun updatePointer(rawX: Float, rawY: Float): StageTarget? {
        if (motionMode == MotionMode.RETURNING ||
            motionMode == MotionMode.PULLBACK_DIRECT ||
            motionMode == MotionMode.QUICK_FADE
        ) {
            return null
        }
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = plan ?: return
        if (width <= 0 || height <= 0) return

        val needsPhysicsFrame = stepPhysics()
        if (motionMode == MotionMode.IDLE) return

        // 在归位着陆的最后 0.08 区间，底层原生桌面已柔和浮现至 70%~100%，舞台图标已精准落回原位 <2px，做极柔和淡出无缝交接
        val landingAlpha = if (motionMode == MotionMode.RETURNING && progress < LANDING_FADE_END) {
            (progress / LANDING_FADE_END).coerceIn(0f, 1f)
        } else {
            1f
        }
        val effectiveAlpha = (quickFadeAlpha * landingAlpha).coerceIn(0f, 1f)
        if (effectiveAlpha <= 0.01f) {
            if (needsPhysicsFrame) postInvalidateOnAnimation()
            return
        }

        val saveLayerAlpha = (effectiveAlpha * 255f).toInt().coerceIn(0, 255)
        if (saveLayerAlpha < 255) {
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), saveLayerAlpha)
        }

        // 1. 仅在原生文件夹展开态叠加柔和半透明暗底；主屏态保持 100% 纯净实时壁纸
        if (p.isOpenFolderMode) {
            folderScrimPaint.alpha = (54f * progress.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), folderScrimPaint)
        }

        // 进入阶段使用轻量底行先行错峰；跟手回退与返程统一零错峰，避免顶行提前冻住导致割裂
        val useStagger = motionMode == MotionMode.CONVERGING

        // 2. 大文件夹 HyperOS 4 流光毛玻璃超椭圆底框
        for (backdrop in p.bigFolderBackdrops) {
            val t = resolveStaggeredT(progress, if (useStagger) backdrop.rowDelay else 0f)
            lerpRect(backdrop.startRect, backdrop.targetRect, t, tempRect)
            drawHyperOsGlassSquircle(canvas, tempRect, isBigFolder = true)
        }

        // 3. 逐帧更新 120fps 悬停缩放，先画普通精灵、置顶画悬停精灵
        var hoveredSprite: StageSprite? = null
        var needsHoverFrame = false
        for (sprite in p.sprites) {
            val isHovered = motionMode == MotionMode.CONVERGING &&
                hoveredTarget != null &&
                sprite.target.key == hoveredTarget?.key
            val targetScale = if (isHovered) HOVER_SCALE else 1f
            val delta = targetScale - sprite.hoverScale
            if (abs(delta) > 0.004f) {
                sprite.hoverScale += delta * 0.34f
                needsHoverFrame = true
            } else {
                sprite.hoverScale = targetScale
            }

            if (isHovered) {
                hoveredSprite = sprite
            } else {
                drawSprite(canvas, sprite, useStagger = useStagger, isHovered = false)
            }
        }
        if (hoveredSprite != null) {
            drawSprite(canvas, hoveredSprite, useStagger = useStagger, isHovered = true)
        }

        // 4. 聚拢阵上方防拇指遮挡的应用名磨砂胶囊
        val activeLabel = if (motionMode == MotionMode.CONVERGING) hoveredTarget?.label else null
        if (p.showLabelBubble && !activeLabel.isNullOrBlank() && progress > 0.45f) {
            val bubbleAlpha = ((progress - 0.45f) / 0.55f).coerceIn(0f, 1f)
            drawLabelBubble(canvas, p, activeLabel, bubbleAlpha)
        }

        if (saveLayerAlpha < 255) {
            canvas.restore()
        }

        if (needsPhysicsFrame || needsHoverFrame) {
            postInvalidateOnAnimation()
        }
    }

    /** 120fps 子步 RK4 临界阻尼弹簧步进与跨图层透明度联动。 */
    private fun stepPhysics(): Boolean {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val rawDt = if (lastStepNs == 0L) 0.0083f else (nowNs - lastStepNs) / 1_000_000_000f
        lastStepNs = nowNs
        val dt = rawDt.coerceIn(0.001f, 0.032f)

        return when (motionMode) {
            MotionMode.IDLE -> false

            MotionMode.PULLBACK_DIRECT -> {
                emitCrossfadeLauncherAlpha()
                false
            }

            MotionMode.CONVERGING -> {
                integrateSpring(target = 1f, response = ENTER_SPRING_RESPONSE, dampingRatio = ENTER_SPRING_DAMPING, dt = dt)
                emitCrossfadeLauncherAlpha()
                val settled = abs(1f - progress) < 0.002f && abs(progressVelocity) < 0.02f
                if (settled) {
                    progress = 1f
                    progressVelocity = 0f
                    callbacks.onLauncherAlphaRequested(0f)
                }
                !settled
            }

            MotionMode.RETURNING -> {
                integrateSpring(target = 0f, response = RETURN_SPRING_RESPONSE, dampingRatio = RETURN_SPRING_DAMPING, dt = dt)
                if (progress < 0f) {
                    progress = 0f
                    progressVelocity = 0f
                }
                emitCrossfadeLauncherAlpha()
                val settled = progress <= 0.004f && abs(progressVelocity) < 0.06f
                if (settled) {
                    progress = 0f
                    progressVelocity = 0f
                    motionMode = MotionMode.IDLE
                    callbacks.onLauncherAlphaRequested(1f)
                    val done = onReturnFinished
                    onReturnFinished = null
                    done?.invoke()
                }
                !settled
            }

            MotionMode.QUICK_FADE -> {
                quickFadeAlpha = (quickFadeAlpha - dt / QUICK_FADE_SEC).coerceAtLeast(0f)
                if (quickFadeAlpha <= 0.01f) {
                    quickFadeAlpha = 0f
                    motionMode = MotionMode.IDLE
                    val done = onQuickFadeFinished
                    onQuickFadeFinished = null
                    done?.invoke()
                    false
                } else {
                    true
                }
            }
        }
    }

    private fun integrateSpring(target: Float, response: Float, dampingRatio: Float, dt: Float) {
        val omega = (2.0 * PI / response).toFloat()
        val omegaSq = omega * omega
        val twoZetaOmega = 2f * dampingRatio * omega
        val subDt = dt * 0.5f
        var x = progress
        var v = progressVelocity
        repeat(2) {
            val a1 = omegaSq * (target - x) - twoZetaOmega * v
            val x2 = x + 0.5f * subDt * v
            val v2 = v + 0.5f * subDt * a1
            val a2 = omegaSq * (target - x2) - twoZetaOmega * v2
            val x3 = x + 0.5f * subDt * v2
            val v3 = v + 0.5f * subDt * a2
            val a3 = omegaSq * (target - x3) - twoZetaOmega * v3
            val x4 = x + subDt * v3
            val v4 = v + subDt * a3
            val a4 = omegaSq * (target - x4) - twoZetaOmega * v4
            x += (subDt / 6f) * (v + 2f * v2 + 2f * v3 + v4)
            v += (subDt / 6f) * (a1 + 2f * a2 + 2f * a3 + a4)
        }
        progress = x.coerceIn(-0.02f, 1.04f)
        progressVelocity = v
    }

    private fun emitCrossfadeLauncherAlpha() {
        val clamped = progress.coerceIn(0f, 1f)
        val launcherAlpha = if (clamped >= CROSSFADE_BAND) {
            0f
        } else {
            val u = 1f - (clamped / CROSSFADE_BAND)
            // 平滑 S 曲线，消除桌面文字/小组件淡入淡出时的线性突变感
            u * u * (3f - 2f * u)
        }
        callbacks.onLauncherAlphaRequested(launcherAlpha)
    }

    // ==================== HyperOS 4 美学绘制 ====================

    private fun drawSprite(canvas: Canvas, sprite: StageSprite, useStagger: Boolean, isHovered: Boolean) {
        val t = resolveStaggeredT(progress, if (useStagger) sprite.rowDelay else 0f)
        lerpRect(sprite.startRect, sprite.targetRect, t, tempRect)
        val scale = sprite.hoverScale

        canvas.save()
        if (scale > 1.002f) {
            canvas.scale(scale, scale, tempRect.centerX(), tempRect.centerY())
        }
        if (isHovered) {
            val haloPad = 4.5f * density
            subTempRect.set(
                tempRect.left - haloPad,
                tempRect.top - haloPad,
                tempRect.right + haloPad,
                tempRect.bottom + haloPad,
            )
            buildSquirclePath(subTempRect, squirclePath)
            canvas.drawPath(squirclePath, hoverHaloPaint)
        }

        when {
            sprite.isOverflowBadge -> drawOverflowExpandIcon(canvas, tempRect, sprite.previewIcons)
            sprite.isSmallFolder -> drawSmallFolderIcon(canvas, tempRect, sprite.previewIcons)
            else -> drawStyledAppIcon(canvas, tempRect, sprite.icon, sprite.target.label)
        }
        canvas.restore()
    }

    private fun drawStyledAppIcon(
        canvas: Canvas,
        rect: RectF,
        styled: LauncherLayoutRepository.StyledIcon?,
        label: String,
    ) {
        if (styled != null && !styled.bitmap.isRecycled) {
            if (styled.isPreStyled) {
                // 已由 HyperOS 4 原生 IconCustomizer 施加主题与超椭圆遮罩，直接高清绘制不二次裁切
                canvas.drawBitmap(styled.bitmap, null, rect, iconPaint)
            } else {
                canvas.save()
                buildSquirclePath(rect, clipPath)
                canvas.clipPath(clipPath)
                canvas.drawBitmap(styled.bitmap, null, rect, iconPaint)
                canvas.restore()
            }
        } else {
            drawHyperOsGlassSquircle(canvas, rect, isBigFolder = false)
            val initial = label.firstOrNull()?.toString() ?: "?"
            fallbackTextPaint.textSize = (rect.width() * 0.38f).coerceIn(10f * density, 22f * density)
            val textY = rect.centerY() - (fallbackTextPaint.descent() + fallbackTextPaint.ascent()) / 2f
            canvas.drawText(initial, rect.centerX(), textY, fallbackTextPaint)
        }
    }

    /** HyperOS 4 1×1 小文件夹：流光毛玻璃超椭圆 + 3×3 最多 9 个真实主题子图标微缩阵。 */
    private fun drawSmallFolderIcon(
        canvas: Canvas,
        rect: RectF,
        previews: List<LauncherLayoutRepository.StyledIcon>,
    ) {
        drawHyperOsGlassSquircle(canvas, rect, isBigFolder = false)
        val pad = rect.width() * 0.115f
        val gap = rect.width() * 0.055f
        val cellSize = (rect.width() - pad * 2f - gap * 2f) / 3f
        val miniRect = RectF()
        for (i in 0 until min(9, previews.size)) {
            val col = i % 3
            val row = i / 3
            val l = rect.left + pad + col * (cellSize + gap)
            val t = rect.top + pad + row * (cellSize + gap)
            miniRect.set(l, t, l + cellSize, t + cellSize)
            drawStyledAppIcon(canvas, miniRect, previews[i], "")
        }
    }

    /** HyperOS 4 大文件夹超限末格：2×2 真实后续子应用微缩预览（无子图标时退回柔光四点）。 */
    private fun drawOverflowExpandIcon(
        canvas: Canvas,
        rect: RectF,
        overflowPreviews: List<LauncherLayoutRepository.StyledIcon>,
    ) {
        if (overflowPreviews.isNotEmpty()) {
            val pad = rect.width() * 0.07f
            val gap = rect.width() * 0.08f
            val cellSize = (rect.width() - pad * 2f - gap) / 2f
            val miniRect = RectF()
            for (i in 0 until min(4, overflowPreviews.size)) {
                val col = i % 2
                val row = i / 2
                val l = rect.left + pad + col * (cellSize + gap)
                val t = rect.top + pad + row * (cellSize + gap)
                miniRect.set(l, t, l + cellSize, t + cellSize)
                drawStyledAppIcon(canvas, miniRect, overflowPreviews[i], "")
            }
            return
        }
        drawHyperOsGlassSquircle(canvas, rect, isBigFolder = false)
        val dotR = rect.width() * 0.105f
        val offset = rect.width() * 0.21f
        val cx = rect.centerX()
        val cy = rect.centerY()
        canvas.drawCircle(cx - offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx - offset, cy + offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy + offset, dotR, dotPaint)
    }

    /** 绘制 HyperOS 4 标志性流光毛玻璃超椭圆（柔光投影 + 纵向半透玻璃填充 + 左上镜面流光细边）。 */
    private fun drawHyperOsGlassSquircle(canvas: Canvas, rect: RectF, isBigFolder: Boolean) {
        if (rect.width() <= 2f || rect.height() <= 2f) return
        // 1. 轻微环境投影增强壁纸分离度
        subTempRect.set(rect.left, rect.top + 1.5f * density, rect.right, rect.bottom + 2.5f * density)
        buildSquirclePath(subTempRect, squirclePath)
        canvas.drawPath(squirclePath, glassShadowPaint)

        // 2. 流光半透明毛玻璃主体填充
        buildSquirclePath(rect, squirclePath)
        val topColor: Int
        val bottomColor: Int
        val rimStart: Int
        val rimEnd: Int
        if (isNightTheme) {
            topColor = if (isBigFolder) Color.argb(122, 66, 70, 82) else Color.argb(128, 72, 76, 88)
            bottomColor = if (isBigFolder) Color.argb(96, 36, 40, 48) else Color.argb(104, 42, 46, 56)
            rimStart = Color.argb(112, 255, 255, 255)
            rimEnd = Color.argb(26, 255, 255, 255)
        } else {
            topColor = if (isBigFolder) Color.argb(138, 255, 255, 255) else Color.argb(148, 255, 255, 255)
            bottomColor = if (isBigFolder) Color.argb(94, 232, 236, 244) else Color.argb(106, 236, 240, 248)
            rimStart = Color.argb(168, 255, 255, 255)
            rimEnd = Color.argb(46, 255, 255, 255)
        }
        glassFillPaint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            topColor, bottomColor, Shader.TileMode.CLAMP,
        )
        canvas.drawPath(squirclePath, glassFillPaint)

        // 3. 左上至右下镜面流光细边
        glassRimPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            rimStart, rimEnd, Shader.TileMode.CLAMP,
        )
        canvas.drawPath(squirclePath, glassRimPaint)
    }

    /** G2 连续超椭圆（Squircle）路径，匹配 HyperOS 4 图标与文件夹弧度。 */
    private fun buildSquirclePath(rect: RectF, out: Path) {
        out.reset()
        val w = rect.width()
        val h = rect.height()
        val r = (min(w, h) * 0.285f).coerceAtMost(min(w, h) * 0.5f)
        val k = r * 0.34f // 连续曲率控制柄偏移（比标准圆弧更圆润过渡）
        val l = rect.left
        val t = rect.top
        val ri = rect.right
        val b = rect.bottom

        out.moveTo(l + r, t)
        out.lineTo(ri - r, t)
        out.cubicTo(ri - k, t, ri, t + k, ri, t + r)
        out.lineTo(ri, b - r)
        out.cubicTo(ri, b - k, ri - k, b, ri - r, b)
        out.lineTo(l + r, b)
        out.cubicTo(l + k, b, l, b - k, l, b - r)
        out.lineTo(l, t + r)
        out.cubicTo(l, t + k, l + k, t, l + r, t)
        out.close()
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
        for (sprite in p.sprites) {
            if (sprite.targetRect.contains(x, y)) {
                return sprite.target
            }
        }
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
        val clamped = rawProgress.coerceIn(0f, 1.04f)
        if (delay <= 0.001f) return clamped
        return ((clamped - delay) / (1f - delay)).coerceIn(0f, 1.04f)
    }

    private fun lerpRect(a: RectF, b: RectF, t: Float, out: RectF) {
        out.set(
            a.left + (b.left - a.left) * t,
            a.top + (b.top - a.top) * t,
            a.right + (b.right - a.right) * t,
            a.bottom + (b.bottom - a.bottom) * t,
        )
    }

    private fun applyThemeColors() {
        isNightTheme = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (isNightTheme) {
            hoverHaloPaint.color = Color.argb(74, 255, 255, 255)
            bubbleBgPaint.color = Color.argb(226, 30, 34, 44)
            bubbleStrokePaint.color = Color.argb(66, 255, 255, 255)
            bubbleTextPaint.color = Color.WHITE
            fallbackTextPaint.color = Color.WHITE
            dotPaint.color = Color.argb(220, 255, 255, 255)
        } else {
            hoverHaloPaint.color = Color.argb(96, 255, 255, 255)
            bubbleBgPaint.color = Color.argb(236, 252, 253, 255)
            bubbleStrokePaint.color = Color.argb(34, 0, 0, 0)
            bubbleTextPaint.color = Color.rgb(22, 24, 30)
            fallbackTextPaint.color = Color.rgb(32, 36, 44)
            dotPaint.color = Color.argb(200, 44, 50, 62)
        }
    }

    companion object {
        private const val ENTER_SPRING_RESPONSE = 0.26f
        private const val ENTER_SPRING_DAMPING = 0.96f
        private const val RETURN_SPRING_RESPONSE = 0.22f
        private const val RETURN_SPRING_DAMPING = 1.0f
        private const val QUICK_FADE_SEC = 0.12f
        private const val CROSSFADE_BAND = 0.24f
        private const val LANDING_FADE_END = 0.08f
        private const val HOVER_SCALE = 1.32f

        fun iconGraphicRectFromCell(cellBounds: android.graphics.Rect): RectF {
            val cw = cellBounds.width().toFloat().coerceAtLeast(1f)
            val ch = cellBounds.height().toFloat().coerceAtLeast(1f)
            val size = min(cw * 0.712f, ch * 0.72f)
            val cx = cellBounds.exactCenterX()
            val top = cellBounds.top + ch * 0.059f
            return RectF(cx - size / 2f, top, cx + size / 2f, top + size)
        }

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
