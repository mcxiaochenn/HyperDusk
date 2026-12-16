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
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min

/**
 * 双层硬件合成舞台容器：
 *  - 底层：由 [HyperOsGlassBackdropHost] 驱动的 HyperOS 4 原生透窗液态玻璃（`PassWindowBlur` + `MiGlass`）池化子 View；
 *  - 顶层：[IconPullDownStageView] 120fps 物理弹簧图标层（高清主题图标、3×3 小文件夹微缩阵、2×2 超限预览、胶囊文字）。
 */
internal class IconPullDownStageContainer(
    context: Context,
    callbacks: IconPullDownStageView.Callbacks,
) : FrameLayout(context) {

    val glassHost = HyperOsGlassBackdropHost(this)
    val stageView = IconPullDownStageView(context, callbacks, glassHost)

    init {
        clipChildren = false
        clipToPadding = false
        addView(
            stageView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        glassHost.onAttachedToWindow()
    }

    override fun onDetachedFromWindow() {
        glassHost.onDetachedFromWindow()
        super.onDetachedFromWindow()
    }
}

/**
 * ColorOS 14 交互 + HyperOS 4 原生液态玻璃美学的 120fps 物理弹簧聚拢舞台视图。
 *
 * 核心特性：
 *  - **120fps 连续物理弹簧引擎（RK4 步进）**：无固定时长跳变，随时可打断、可 1:1 跟手回退并继承释放速度；
 *  - **跨图层柔和融合**：在 `progress ∈ [0, 0.24]` 区间与底层 `com.miui.home` `SurfaceControl` 透明度连续联动，
 *    让小组件、图标文字与 Dock 无缝淡入淡出，彻底消除回弹割裂感；
 *  - **HyperOS 4 原生液态玻璃渲染**：大文件夹、2×1 宽文件夹、1×1 小文件夹与顶部胶囊均交由底层
 *    [HyperOsGlassBackdropHost] 驱动的硬件透窗 `MiGlass` 渲染，顶层叠加高清主题图标与柔和环境投影。
 */
internal class IconPullDownStageView(
    context: Context,
    private val callbacks: Callbacks,
    private val glassHost: HyperOsGlassBackdropHost,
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
    private val scaledTempRect = RectF()
    private val subTempRect = RectF()
    private val squirclePath = Path()
    private val clipPath = Path()

    private val folderScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
    }
    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * density
    }
    private val glassShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(34, 0, 0, 0)
    }
    private val iconShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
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

    override fun onDetachedFromWindow() {
        glassHost.releaseAll()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = plan ?: run {
            glassHost.releaseAll()
            return
        }
        if (width <= 0 || height <= 0) return

        glassHost.beginFrame(isNightTheme)

        val needsPhysicsFrame = stepPhysics()
        if (motionMode == MotionMode.IDLE) {
            glassHost.releaseAll()
            return
        }

        // 在归位着陆的最后 0.08 区间，底层原生桌面已柔和浮现至 70%~100%，舞台图标已精准落回原位 <2px，做极柔和淡出无缝交接
        val landingAlpha = if (motionMode == MotionMode.RETURNING && progress < LANDING_FADE_END) {
            (progress / LANDING_FADE_END).coerceIn(0f, 1f)
        } else {
            1f
        }
        val effectiveAlpha = (quickFadeAlpha * landingAlpha).coerceIn(0f, 1f)
        if (effectiveAlpha <= 0.01f) {
            glassHost.endFrame()
            if (needsPhysicsFrame) postInvalidateOnAnimation()
            return
        }

        iconPaint.alpha = (effectiveAlpha * 255f).toInt().coerceIn(0, 255)

        // 1. 仅在原生文件夹展开态叠加柔和半透明暗底；主屏态保持 100% 纯净实时壁纸
        if (p.isOpenFolderMode) {
            folderScrimPaint.alpha = (54f * progress.coerceIn(0f, 1f) * effectiveAlpha).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), folderScrimPaint)
        }

        // 进入阶段使用轻量底行先行错峰；跟手回退与返程统一零错峰，避免顶行提前冻住导致割裂
        val useStagger = motionMode == MotionMode.CONVERGING

        // 2. 大文件夹（2×2 / 2×1）HyperOS 4 硬件透窗液态玻璃底框
        for (backdrop in p.bigFolderBackdrops) {
            val t = resolveStaggeredT(progress, if (useStagger) backdrop.rowDelay else 0f)
            lerpRect(backdrop.startRect, backdrop.targetRect, t, tempRect)
            drawHyperOsGlassSquircle(
                canvas = canvas,
                rect = tempRect,
                kind = HyperOsGlassBackdropHost.Kind.BIG_FOLDER,
                alphaFactor = effectiveAlpha,
            )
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
                drawSprite(canvas, sprite, useStagger = useStagger, isHovered = false, alphaFactor = effectiveAlpha)
            }
        }
        if (hoveredSprite != null) {
            drawSprite(canvas, hoveredSprite, useStagger = useStagger, isHovered = true, alphaFactor = effectiveAlpha)
        }

        // 4. 聚拢阵上方防拇指遮挡的硬件液态玻璃应用名胶囊
        val activeLabel = if (motionMode == MotionMode.CONVERGING) hoveredTarget?.label else null
        if (p.showLabelBubble && !activeLabel.isNullOrBlank() && progress > 0.45f) {
            val bubbleAlpha = ((progress - 0.45f) / 0.55f).coerceIn(0f, 1f) * effectiveAlpha
            drawLabelBubble(canvas, p, activeLabel, bubbleAlpha)
        }

        glassHost.endFrame()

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
            u * u * (3f - 2f * u)
        }
        callbacks.onLauncherAlphaRequested(launcherAlpha)
    }

    // ==================== HyperOS 4 美学绘制 ====================

    private fun drawSprite(
        canvas: Canvas,
        sprite: StageSprite,
        useStagger: Boolean,
        isHovered: Boolean,
        alphaFactor: Float,
    ) {
        val t = resolveStaggeredT(progress, if (useStagger) sprite.rowDelay else 0f)
        lerpRect(sprite.startRect, sprite.targetRect, t, tempRect)
        val scale = sprite.hoverScale
        if (scale > 1.002f) {
            val cx = tempRect.centerX()
            val cy = tempRect.centerY()
            val hw = tempRect.width() * 0.5f * scale
            val hh = tempRect.height() * 0.5f * scale
            scaledTempRect.set(cx - hw, cy - hh, cx + hw, cy + hh)
        } else {
            scaledTempRect.set(tempRect)
        }

        if (isHovered) {
            val haloPad = 4.5f * density * scale
            subTempRect.set(
                scaledTempRect.left - haloPad,
                scaledTempRect.top - haloPad,
                scaledTempRect.right + haloPad,
                scaledTempRect.bottom + haloPad,
            )
            buildSquirclePath(subTempRect, squirclePath)
            val prevHaloAlpha = hoverHaloPaint.alpha
            hoverHaloPaint.alpha = (prevHaloAlpha * alphaFactor).toInt().coerceIn(0, 255)
            canvas.drawPath(squirclePath, hoverHaloPaint)
            hoverHaloPaint.alpha = prevHaloAlpha
        }

        when {
            sprite.isOverflowBadge -> drawOverflowExpandIcon(canvas, scaledTempRect, sprite.previewIcons, alphaFactor)
            sprite.isSmallFolder -> drawSmallFolderIcon(canvas, scaledTempRect, sprite.previewIcons, alphaFactor)
            else -> drawStyledAppIcon(
                canvas = canvas,
                rect = scaledTempRect,
                styled = sprite.icon,
                label = sprite.target.label,
                alphaFactor = alphaFactor,
                drawShadow = true,
            )
        }
    }

    private fun drawStyledAppIcon(
        canvas: Canvas,
        rect: RectF,
        styled: LauncherLayoutRepository.StyledIcon?,
        label: String,
        alphaFactor: Float,
        drawShadow: Boolean,
    ) {
        if (styled != null && !styled.bitmap.isRecycled) {
            if (drawShadow && rect.width() >= 20f * density) {
                drawIconAmbientShadow(canvas, rect, alphaFactor)
            }
            if (styled.isPreStyled) {
                canvas.drawBitmap(styled.bitmap, null, rect, iconPaint)
            } else {
                canvas.save()
                buildSquirclePath(rect, clipPath)
                canvas.clipPath(clipPath)
                canvas.drawBitmap(styled.bitmap, null, rect, iconPaint)
                canvas.restore()
            }
        } else {
            drawHyperOsGlassSquircle(
                canvas = canvas,
                rect = rect,
                kind = HyperOsGlassBackdropHost.Kind.SMALL_FOLDER,
                alphaFactor = alphaFactor,
            )
            val initial = label.firstOrNull()?.toString() ?: "?"
            fallbackTextPaint.textSize = (rect.width() * 0.38f).coerceIn(10f * density, 22f * density)
            val prevAlpha = fallbackTextPaint.alpha
            fallbackTextPaint.alpha = (prevAlpha * alphaFactor).toInt().coerceIn(0, 255)
            val textY = rect.centerY() - (fallbackTextPaint.descent() + fallbackTextPaint.ascent()) / 2f
            canvas.drawText(initial, rect.centerX(), textY, fallbackTextPaint)
            fallbackTextPaint.alpha = prevAlpha
        }
    }

    /** 双层轻量柔和环境投影，让浅色图标在亮壁纸上获得原生 HyperOS 4 立体浮起感（120fps 零额外离屏开销）。 */
    private fun drawIconAmbientShadow(canvas: Canvas, rect: RectF, alphaFactor: Float) {
        val a = alphaFactor.coerceIn(0f, 1f)
        if (a <= 0.05f) return

        // 外层漫反射柔影
        val spread = 1.2f * density
        val dyOuter = 1.9f * density
        subTempRect.set(
            rect.left - spread * 0.5f,
            rect.top + dyOuter * 0.4f,
            rect.right + spread * 0.5f,
            rect.bottom + dyOuter,
        )
        buildSquirclePath(subTempRect, squirclePath)
        iconShadowPaint.alpha = (14f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(squirclePath, iconShadowPaint)

        // 内层贴近接触影
        val dyInner = 1.0f * density
        subTempRect.set(rect.left, rect.top + dyInner * 0.5f, rect.right, rect.bottom + dyInner)
        buildSquirclePath(subTempRect, squirclePath)
        iconShadowPaint.alpha = (22f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(squirclePath, iconShadowPaint)
    }

    /** HyperOS 4 1×1 小文件夹：硬件透窗液态玻璃底框 + 3×3 最多 9 个真实主题子图标微缩阵。 */
    private fun drawSmallFolderIcon(
        canvas: Canvas,
        rect: RectF,
        previews: List<LauncherLayoutRepository.StyledIcon>,
        alphaFactor: Float,
    ) {
        drawHyperOsGlassSquircle(
            canvas = canvas,
            rect = rect,
            kind = HyperOsGlassBackdropHost.Kind.SMALL_FOLDER,
            alphaFactor = alphaFactor,
        )
        val pad = rect.width() * 0.12f
        val gap = rect.width() * 0.055f
        val cellSize = (rect.width() - pad * 2f - gap * 2f) / 3f
        val miniRect = RectF()
        for (i in 0 until min(9, previews.size)) {
            val col = i % 3
            val row = i / 3
            val l = rect.left + pad + col * (cellSize + gap)
            val t = rect.top + pad + row * (cellSize + gap)
            miniRect.set(l, t, l + cellSize, t + cellSize)
            drawStyledAppIcon(canvas, miniRect, previews[i], "", alphaFactor, drawShadow = false)
        }
    }

    /** HyperOS 4 大文件夹超限末格：2×2 真实后续子应用微缩预览（无子图标时退回柔光四点）。 */
    private fun drawOverflowExpandIcon(
        canvas: Canvas,
        rect: RectF,
        overflowPreviews: List<LauncherLayoutRepository.StyledIcon>,
        alphaFactor: Float,
    ) {
        if (overflowPreviews.isNotEmpty()) {
            val pad = rect.width() * 0.055f
            val gap = rect.width() * 0.075f
            val cellSize = (rect.width() - pad * 2f - gap) / 2f
            val miniRect = RectF()
            for (i in 0 until min(4, overflowPreviews.size)) {
                val col = i % 2
                val row = i / 2
                val l = rect.left + pad + col * (cellSize + gap)
                val t = rect.top + pad + row * (cellSize + gap)
                miniRect.set(l, t, l + cellSize, t + cellSize)
                drawStyledAppIcon(canvas, miniRect, overflowPreviews[i], "", alphaFactor, drawShadow = false)
            }
            return
        }
        drawHyperOsGlassSquircle(
            canvas = canvas,
            rect = rect,
            kind = HyperOsGlassBackdropHost.Kind.SMALL_FOLDER,
            alphaFactor = alphaFactor,
        )
        val dotR = rect.width() * 0.105f
        val offset = rect.width() * 0.21f
        val cx = rect.centerX()
        val cy = rect.centerY()
        val prevAlpha = dotPaint.alpha
        dotPaint.alpha = (prevAlpha * alphaFactor).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx - offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy - offset, dotR, dotPaint)
        canvas.drawCircle(cx - offset, cy + offset, dotR, dotPaint)
        canvas.drawCircle(cx + offset, cy + offset, dotR, dotPaint)
        dotPaint.alpha = prevAlpha
    }

    /**
     * 提交 HyperOS 4 液态玻璃底框：
     *  - `NATIVE_MIGLASS`：完全交由底层硬件 `PassWindowBlur + MiGlass` 渲染（真实光学折射、双角流光高光与硬件投影），
     *    Canvas 层零多余白膜与生硬描边；
     *  - `NATIVE_MIBLUR`：硬件透窗毛玻璃 + 极淡折射流光细边；
     *  - `CANVAS_FALLBACK`：降级为深邃霜玻璃渐变 + 双角折射高光（还原图 1 暗调磨砂轮廓）。
     */
    private fun drawHyperOsGlassSquircle(
        canvas: Canvas,
        rect: RectF,
        kind: HyperOsGlassBackdropHost.Kind,
        alphaFactor: Float,
    ) {
        if (rect.width() <= 2f || rect.height() <= 2f) return
        val a = alphaFactor.coerceIn(0f, 1f)
        val isBigFolder = kind == HyperOsGlassBackdropHost.Kind.BIG_FOLDER
        val cornerRatio = if (isBigFolder) 0.255f else 0.285f
        val cornerPx = min(rect.width(), rect.height()) * cornerRatio

        val hardwareHandled = glassHost.updateGlassRegion(
            rect = rect,
            cornerRadiusPx = cornerPx,
            alphaFloat = a,
            kind = kind,
            isNightTheme = isNightTheme,
        )

        if (hardwareHandled) {
            // 原生 MiGlass 已自带完整光学高光棱边与投影，直接返回保持纯净原生质感
            if (glassHost.activeTier == HyperOsGlassBackdropHost.Tier.NATIVE_MIGLASS) {
                return
            }
            // NATIVE_MIBLUR（无 MiGlass 着色器）时补一层极细腻的光学流光细边
            buildSquirclePath(rect, squirclePath, cornerRatio)
            drawDualCornerGlassRim(canvas, rect, squirclePath, a * 0.72f)
            return
        }

        // CANVAS_FALLBACK：深邃中性霜化毛玻璃（避免图 2 单薄白膜感）+ 双角折射高光
        subTempRect.set(rect.left, rect.top + 1.5f * density, rect.right, rect.bottom + 2.5f * density)
        buildSquirclePath(subTempRect, squirclePath, cornerRatio)
        glassShadowPaint.alpha = (38f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(squirclePath, glassShadowPaint)

        buildSquirclePath(rect, squirclePath, cornerRatio)
        val topColor: Int
        val bottomColor: Int
        if (isNightTheme) {
            topColor = scaleColorAlpha(Color.argb(142, 42, 46, 56), a)
            bottomColor = scaleColorAlpha(Color.argb(122, 24, 28, 36), a)
        } else {
            topColor = scaleColorAlpha(Color.argb(118, 54, 58, 68), a)
            bottomColor = scaleColorAlpha(Color.argb(96, 36, 40, 50), a)
        }
        glassFillPaint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            topColor, bottomColor, Shader.TileMode.CLAMP,
        )
        canvas.drawPath(squirclePath, glassFillPaint)
        drawDualCornerGlassRim(canvas, rect, squirclePath, a)
    }

    /** 还原 HyperOS 4 液态玻璃左上 + 右下双角自然折射高光（中段衰减，不呈生硬单调白框）。 */
    private fun drawDualCornerGlassRim(canvas: Canvas, rect: RectF, path: Path, alphaFactor: Float) {
        val bright = scaleColorAlpha(Color.argb(if (isNightTheme) 128 else 156, 255, 255, 255), alphaFactor)
        val soft = scaleColorAlpha(Color.argb(24, 255, 255, 255), alphaFactor)
        val warm = scaleColorAlpha(Color.argb(if (isNightTheme) 96 else 122, 255, 250, 244), alphaFactor)
        glassRimPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(bright, soft, soft, warm),
            floatArrayOf(0f, 0.34f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, glassRimPaint)
    }

    private fun scaleColorAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    /** G2 连续超椭圆（Squircle）路径，匹配 HyperOS 4 图标与文件夹弧度。 */
    private fun buildSquirclePath(rect: RectF, out: Path, cornerRatio: Float = 0.285f) {
        out.reset()
        val w = rect.width()
        val h = rect.height()
        val r = (min(w, h) * cornerRatio).coerceAtMost(min(w, h) * 0.5f)
        val k = r * 0.34f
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
        val hardwareHandled = glassHost.updateGlassRegion(
            rect = rect,
            cornerRadiusPx = bubbleH / 2f,
            alphaFloat = alphaFactor,
            kind = HyperOsGlassBackdropHost.Kind.LABEL_BUBBLE,
            isNightTheme = isNightTheme,
        )

        val prevTextAlpha = bubbleTextPaint.alpha
        bubbleTextPaint.alpha = (prevTextAlpha * alphaFactor).toInt().coerceIn(0, 255)

        if (!hardwareHandled) {
            val prevBgAlpha = bubbleBgPaint.alpha
            val prevStrokeAlpha = bubbleStrokePaint.alpha
            bubbleBgPaint.alpha = (prevBgAlpha * alphaFactor).toInt().coerceIn(0, 255)
            bubbleStrokePaint.alpha = (prevStrokeAlpha * alphaFactor).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, bubbleH / 2f, bubbleH / 2f, bubbleBgPaint)
            canvas.drawRoundRect(rect, bubbleH / 2f, bubbleH / 2f, bubbleStrokePaint)
            bubbleBgPaint.alpha = prevBgAlpha
            bubbleStrokePaint.alpha = prevStrokeAlpha
        }

        val textY = rect.centerY() - (bubbleTextPaint.descent() + bubbleTextPaint.ascent()) / 2f
        canvas.drawText(label, cx, textY, bubbleTextPaint)
        bubbleTextPaint.alpha = prevTextAlpha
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
            hoverHaloPaint.color = Color.argb(72, 255, 255, 255)
            bubbleBgPaint.color = Color.argb(226, 30, 34, 44)
            bubbleStrokePaint.color = Color.argb(66, 255, 255, 255)
            bubbleTextPaint.color = Color.WHITE
            fallbackTextPaint.color = Color.WHITE
            dotPaint.color = Color.argb(220, 255, 255, 255)
        } else {
            hoverHaloPaint.color = Color.argb(92, 255, 255, 255)
            bubbleBgPaint.color = Color.argb(236, 252, 253, 255)
            bubbleStrokePaint.color = Color.argb(34, 0, 0, 0)
            bubbleTextPaint.color = Color.rgb(22, 24, 30)
            fallbackTextPaint.color = Color.WHITE
            dotPaint.color = Color.argb(215, 255, 255, 255)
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

        /**
         * 计算聚拢图标阵几何参数：
         * 采用独立列间距（`10dp`）与行间距（`12dp`），避免上下两个 2×2 大文件夹贴死，
         * 同时保证 1×1 App 图标、1×1 小文件夹、2×2 与 2×1 大文件夹外框严格对齐。
         */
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
            val maxClusterW = min(screenW * 0.59f, 246f * density)
            val maxClusterH = screenH * 0.48f

            var colGap = 10f * density
            var rowGap = 12f * density
            var iconSize = ((maxClusterW - (safeCols - 1) * colGap) / safeCols).coerceIn(38f * density, 52f * density)
            val naturalH = safeRows * iconSize + (safeRows - 1) * rowGap
            if (naturalH > maxClusterH) {
                val scale = maxClusterH / naturalH
                iconSize *= scale
                colGap *= scale
                rowGap *= scale
            }
            val clusterW = safeCols * iconSize + (safeCols - 1) * colGap
            val clusterH = safeRows * iconSize + (safeRows - 1) * rowGap
            val left = if (side == EdgePullDownStateMachine.Side.RIGHT) {
                screenW - sideMargin - clusterW
            } else {
                sideMargin
            }
            val top = screenH - bottomMargin - clusterH
            return ClusterMetrics(
                bounds = RectF(left, top, left + clusterW, top + clusterH),
                iconSize = iconSize,
                colGap = colGap,
                rowGap = rowGap,
                cellStepX = iconSize + colGap,
                cellStepY = iconSize + rowGap,
            )
        }

        fun rowsForCount(count: Int, cols: Int): Int =
            ceil(count / cols.coerceAtLeast(1).toFloat()).toInt().coerceAtLeast(1)
    }

    internal data class ClusterMetrics(
        val bounds: RectF,
        val iconSize: Float,
        val colGap: Float,
        val rowGap: Float,
        val cellStepX: Float,
        val cellStepY: Float,
    )
}
