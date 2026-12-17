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
 * ColorOS 14 交互 + HyperOS 4 液态玻璃美学的单一画布 120fps 物理弹簧聚拢舞台视图。
 *
 * 严格遵循确定性画家算法（底层 GPU AGSL 液态玻璃 → 顶层 196px 统一超圆图标/缩略阵/胶囊文字）：
 *  - **HyperOS 4 真·液态玻璃**：[HyperOs4LiquidGlassShader] 基于 [WallpaperBlurEngine] 对齐的
 *    奶油模糊壁纸做单遍 GPU 光学折射、暖调饱和度分级与双角流光高光；
 *  - **像素级统一超圆**：所有 1×1 App（含 QQ 等旧圆角图标）、1×1 小文件夹、2×2 与 2×1 大文件夹
 *    共享同一套 HyperOS 4 `supercircleSdf` 轮廓与同心圆角层级；
 *  - **零重影交接与 120fps RK4 弹簧**：第 0 帧原位 0px 锁定提交后立即隐藏桌面再起飞，杜绝重影。
 */
internal class IconPullDownStageView(
    context: Context,
    private val callbacks: Callbacks,
    private val wallpaperBlurEngine: WallpaperBlurEngine,
    private val glassShader: HyperOs4LiquidGlassShader,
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
        val pageIndex: Int,
        val totalPages: Int,
        val sprites: List<StageSprite>,
        val bigFolderBackdrops: List<BigFolderBackdrop>,
        val clusterBounds: RectF,
        val startIconSizeRef: Float,
        val targetIconSizeRef: Float,
        val hitCellStep: Float,
        val showLabelBubble: Boolean,
    )

    private enum class MotionMode { IDLE, CONVERGING, PULLBACK_DIRECT, RETURNING, QUICK_FADE }

    private var plan: StagePlan? = null
    private var hoveredTarget: StageTarget? = null
    private var motionMode: MotionMode = MotionMode.IDLE
    private var holdingFirstFrame: Boolean = false
    private var progress: Float = 0f
    private var progressVelocity: Float = 0f
    private var quickFadeAlpha: Float = 1f
    private var lastStepNs: Long = 0L
    private var onReturnFinished: (() -> Unit)? = null
    private var onQuickFadeFinished: (() -> Unit)? = null
    private var isNightTheme: Boolean = false
    private var currentBlurShaders: WallpaperBlurEngine.AlignedBlurShaders? = null
    private var hasBlurredWallpaper: Boolean = false

    private val density = resources.displayMetrics.density
    private val tempRect = RectF()
    private val scaledTempRect = RectF()
    private val subTempRect = RectF()
    private val insetTempRect = RectF()
    private val squirclePath = Path()
    private val clipPath = Path()

    private val folderScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
    }
    private val blurredWallpaperPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassOuterEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.65f * density
    }
    private val glassRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
    }
    private val glassShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 0, 0, 0)
    }
    private val iconShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
    }
    private val hoverHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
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
        holdingFirstFrame = true
        progress = 0f
        progressVelocity = 1.4f
        quickFadeAlpha = 1f
        onReturnFinished = null
        onQuickFadeFinished = null
        lastStepNs = SystemClock.elapsedRealtimeNanos()
        wallpaperBlurEngine.ensureWarm()
        applyThemeColors()
        invalidate()

        // 第 0 帧严格按桌面原位 0px 锁定提交，提交瞬间立即隐藏原生桌面再启动弹簧飞落，彻底杜绝双重重影
        postOnAnimation {
            if (plan === stagePlan && motionMode == MotionMode.CONVERGING) {
                holdingFirstFrame = false
                callbacks.onLauncherAlphaRequested(0f)
                onFirstFrameCommitted()
                lastStepNs = SystemClock.elapsedRealtimeNanos()
                postInvalidateOnAnimation()
            }
        }
    }

    /** 进入或更新 1:1 跟手回退态（`p: 1f → 0f`），随时可打断。 */
    fun setDirectPullbackProgress(p: Float, velocityHint: Float) {
        if (motionMode == MotionMode.QUICK_FADE || motionMode == MotionMode.IDLE) return
        holdingFirstFrame = false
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
        holdingFirstFrame = false
        motionMode = MotionMode.CONVERGING
        onReturnFinished = null
        callbacks.onLauncherAlphaRequested(0f)
        lastStepNs = SystemClock.elapsedRealtimeNanos()
        postInvalidateOnAnimation()
    }

    /** 继承手指释放瞬间的归一化速度 `initialVelocity`（负数表示向原位归回），临界阻尼弹簧平滑归位。 */
    fun releaseToReturn(initialVelocity: Float, onReturned: () -> Unit) {
        if (motionMode == MotionMode.QUICK_FADE) return
        holdingFirstFrame = false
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
        holdingFirstFrame = false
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

        // 每帧绑定一次屏幕坐标 0px 对齐的双尺度高斯模糊壁纸 Shader 对（9dp 局部 + 48dp 宽域）
        val alignedShaders = wallpaperBlurEngine.getAlignedShaders(
            viewW = width.toFloat(),
            viewH = height.toFloat(),
            pageIndex = p.pageIndex,
            totalPages = p.totalPages,
        )
        currentBlurShaders = alignedShaders
        hasBlurredWallpaper = alignedShaders != null
        if (alignedShaders != null) {
            blurredWallpaperPaint.shader = alignedShaders.localShader
        }
        iconPaint.alpha = (effectiveAlpha * 255f).toInt().coerceIn(0, 255)

        // 1. 仅在原生文件夹展开态叠加柔和半透明暗底；主屏态保持 100% 纯净实时壁纸
        if (p.isOpenFolderMode) {
            folderScrimPaint.alpha = (54f * progress.coerceIn(0f, 1f) * effectiveAlpha).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), folderScrimPaint)
        }

        // 进入阶段使用轻量底行先行错峰；跟手回退与返程统一零错峰，避免顶行提前冻住导致割裂
        val useStagger = motionMode == MotionMode.CONVERGING

        // 2. 底层：大文件夹（2×2 / 2×1）HyperOS 4 液态玻璃底框（统一同心超圆半径）
        for (backdrop in p.bigFolderBackdrops) {
            val t = resolveStaggeredT(progress, if (useStagger) backdrop.rowDelay else 0f)
            lerpRect(backdrop.startRect, backdrop.targetRect, t, tempRect)
            val curIconSize = p.startIconSizeRef + (p.targetIconSizeRef - p.startIconSizeRef) * t.coerceIn(0f, 1f)
            drawHyperOsGlassSquircle(
                canvas = canvas,
                rect = tempRect,
                isBigFolder = true,
                iconSizeRef = curIconSize,
                alphaFactor = effectiveAlpha,
            )
        }

        // 3. 顶层：逐帧更新 120fps 悬停缩放，先画普通精灵、置顶画悬停精灵（绝不被底框遮挡）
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

        // 4. 最顶层：聚拢阵上方防拇指遮挡的真高斯模糊液态玻璃应用名胶囊
        val activeLabel = if (motionMode == MotionMode.CONVERGING) hoveredTarget?.label else null
        if (p.showLabelBubble && !activeLabel.isNullOrBlank() && progress > 0.45f) {
            val bubbleAlpha = ((progress - 0.45f) / 0.55f).coerceIn(0f, 1f) * effectiveAlpha
            drawLabelBubble(canvas, p, activeLabel, bubbleAlpha)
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
                if (holdingFirstFrame) {
                    progress = 0f
                    return true
                }
                integrateSpring(target = 1f, response = ENTER_SPRING_RESPONSE, dampingRatio = ENTER_SPRING_DAMPING, dt = dt)
                callbacks.onLauncherAlphaRequested(0f)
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
        // 仅在归位/回退至距原生位置 < 6% 区间才无感浮现底层桌面，避免中程双重重影
        val launcherAlpha = if (clamped >= RETURN_CROSSFADE_BAND) {
            0f
        } else {
            val u = 1f - (clamped / RETURN_CROSSFADE_BAND)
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
            val haloRadius = HyperOs4LiquidGlassShader.folderCornerRadius(subTempRect, isBigFolder = false, iconSizeRef = subTempRect.width())
            HyperOs4LiquidGlassShader.buildSupercirclePath(subTempRect, haloRadius, squirclePath)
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
            // 所有 1×1 App 图标与子图标统一通过 HyperOS 4 精确 supercircle 轮廓裁切（杜绝 QQ 等旧方角图标圆角不齐）
            val r = min(rect.width(), rect.height()) * HyperOs4LiquidGlassShader.ICON_RADIUS_RATIO
            canvas.save()
            HyperOs4LiquidGlassShader.buildSupercirclePath(rect, r, clipPath)
            canvas.clipPath(clipPath)
            canvas.drawBitmap(styled.bitmap, null, rect, iconPaint)
            canvas.restore()
        } else {
            drawHyperOsGlassSquircle(
                canvas = canvas,
                rect = rect,
                isBigFolder = false,
                iconSizeRef = rect.width(),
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

    /** 双层轻量柔和环境投影，让浅色图标在亮壁纸上获得原生 HyperOS 4 立体浮起感。 */
    private fun drawIconAmbientShadow(canvas: Canvas, rect: RectF, alphaFactor: Float) {
        val a = alphaFactor.coerceIn(0f, 1f)
        if (a <= 0.05f) return

        val spread = 1.2f * density
        val dyOuter = 1.9f * density
        subTempRect.set(
            rect.left - spread * 0.5f,
            rect.top + dyOuter * 0.4f,
            rect.right + spread * 0.5f,
            rect.bottom + dyOuter,
        )
        val rOuter = min(subTempRect.width(), subTempRect.height()) * HyperOs4LiquidGlassShader.ICON_RADIUS_RATIO
        HyperOs4LiquidGlassShader.buildSupercirclePath(subTempRect, rOuter, squirclePath)
        iconShadowPaint.alpha = (14f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(squirclePath, iconShadowPaint)

        val dyInner = 1.0f * density
        subTempRect.set(rect.left, rect.top + dyInner * 0.5f, rect.right, rect.bottom + dyInner)
        val rInner = min(subTempRect.width(), subTempRect.height()) * HyperOs4LiquidGlassShader.ICON_RADIUS_RATIO
        HyperOs4LiquidGlassShader.buildSupercirclePath(subTempRect, rInner, squirclePath)
        iconShadowPaint.alpha = (22f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(squirclePath, iconShadowPaint)
    }

    /** HyperOS 4 1×1 小文件夹：精确匹配原生 `pay`（`24 / 44 / 7` @ `195px`）3×3 微缩阵与液态玻璃底框。 */
    private fun drawSmallFolderIcon(
        canvas: Canvas,
        rect: RectF,
        previews: List<LauncherLayoutRepository.StyledIcon>,
        alphaFactor: Float,
    ) {
        drawHyperOsGlassSquircle(
            canvas = canvas,
            rect = rect,
            isBigFolder = false,
            iconSizeRef = rect.width(),
            alphaFactor = alphaFactor,
        )
        val pad = rect.width() * 0.123f
        val gap = rect.width() * 0.036f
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
            val pad = rect.width() * 0.048f
            val gap = rect.width() * 0.068f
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
            isBigFolder = false,
            iconSizeRef = rect.width(),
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
     * 绘制 HyperOS 4 液态毛玻璃超圆：
     * 优先走 GPU AGSL [HyperOs4LiquidGlassShader]（真·壁纸奶油模糊 + 边缘折射 + 暖调自适应分级 +
     * 双角光学流光高光）；若着色器不可用则无缝回退至 Canvas 同源超圆绘制。
     */
    private fun drawHyperOsGlassSquircle(
        canvas: Canvas,
        rect: RectF,
        isBigFolder: Boolean,
        iconSizeRef: Float,
        alphaFactor: Float,
    ) {
        if (rect.width() <= 2f || rect.height() <= 2f) return
        val a = alphaFactor.coerceIn(0f, 1f)
        val radius = HyperOs4LiquidGlassShader.folderCornerRadius(rect, isBigFolder, iconSizeRef)

        // 1. 极克制外侧环境投影（与原生实测外侧 -3/255 级柔和暗影一致，避免外圈发脏）
        subTempRect.set(rect.left, rect.top + 0.8f * density, rect.right, rect.bottom + 1.4f * density)
        HyperOs4LiquidGlassShader.buildSupercirclePath(subTempRect, radius, squirclePath)
        glassShadowPaint.alpha = (14f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(squirclePath, glassShadowPaint)

        // 2. 优先走 HyperOS 4 双尺度 GPU AGSL 液态玻璃单遍合成（9dp 局部 + 48dp 宽域 + MIUI ColorBurn + 贴边丝绸高光）
        val blurShaders = currentBlurShaders
        if (blurShaders != null && glassShader.drawGlass(
                canvas = canvas,
                backdropShader = blurShaders.localShader,
                wideBackdropShader = blurShaders.wideShader,
                rect = rect,
                radius = radius,
                density = density,
                alpha = a,
                isNight = isNightTheme,
                isCapsule = false,
            )
        ) {
            return
        }

        // 3. 兜底路径：Canvas 同源超圆 + 模糊壁纸填充 + 霜玻璃叠层 + 双角高光
        HyperOs4LiquidGlassShader.buildSupercirclePath(rect, radius, squirclePath)
        if (hasBlurredWallpaper) {
            blurredWallpaperPaint.alpha = (255f * a).toInt().coerceIn(0, 255)
            canvas.drawPath(squirclePath, blurredWallpaperPaint)
        }

        val topColor: Int
        val bottomColor: Int
        if (hasBlurredWallpaper) {
            if (isNightTheme) {
                topColor = scaleColorAlpha(Color.argb(88, 28, 26, 32), a)
                bottomColor = scaleColorAlpha(Color.argb(66, 16, 14, 20), a)
            } else {
                topColor = scaleColorAlpha(Color.argb(46, 36, 32, 34), a)
                bottomColor = scaleColorAlpha(Color.argb(64, 20, 18, 22), a)
            }
        } else {
            if (isNightTheme) {
                topColor = scaleColorAlpha(Color.argb(148, 42, 46, 56), a)
                bottomColor = scaleColorAlpha(Color.argb(126, 24, 28, 36), a)
            } else {
                topColor = scaleColorAlpha(Color.argb(122, 54, 58, 68), a)
                bottomColor = scaleColorAlpha(Color.argb(102, 36, 40, 50), a)
            }
        }
        glassFillPaint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            topColor, bottomColor, Shader.TileMode.CLAMP,
        )
        canvas.drawPath(squirclePath, glassFillPaint)

        glassOuterEdgePaint.color = scaleColorAlpha(Color.argb(if (isNightTheme) 50 else 38, 0, 0, 0), a)
        canvas.drawPath(squirclePath, glassOuterEdgePaint)

        val inset = 0.55f * density
        insetTempRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
        val insetRadius = (radius - inset).coerceAtLeast(1f)
        HyperOs4LiquidGlassShader.buildSupercirclePath(insetTempRect, insetRadius, squirclePath)
        drawDualCornerGlassRim(canvas, insetTempRect, squirclePath, a)
    }

    /** 还原 HyperOS 4 液态玻璃左上 + 右下双角自然折射高光（中段衰减，不呈生硬单调白框）。 */
    private fun drawDualCornerGlassRim(canvas: Canvas, rect: RectF, path: Path, alphaFactor: Float) {
        val bright = scaleColorAlpha(Color.argb(if (isNightTheme) 134 else 174, 255, 255, 255), alphaFactor)
        val soft = scaleColorAlpha(Color.argb(26, 255, 255, 255), alphaFactor)
        val warm = scaleColorAlpha(Color.argb(if (isNightTheme) 98 else 136, 255, 250, 244), alphaFactor)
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
        val radius = bubbleH / 2f
        val a = alphaFactor.coerceIn(0f, 1f)

        // 1. 胶囊柔影
        subTempRect.set(rect.left, rect.top + 1.5f * density, rect.right, rect.bottom + 2.5f * density)
        glassShadowPaint.alpha = (38f * a).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(subTempRect, radius, radius, glassShadowPaint)

        // 2. 优先走 GPU AGSL 双尺度液态玻璃胶囊底；未就绪时回退 Canvas 磨砂底
        val blurShaders = currentBlurShaders
        val drewGpuCapsule = blurShaders != null && glassShader.drawGlass(
            canvas = canvas,
            backdropShader = blurShaders.localShader,
            wideBackdropShader = blurShaders.wideShader,
            rect = rect,
            radius = radius,
            density = density,
            alpha = a,
            isNight = isNightTheme,
            isCapsule = true,
        )
        val prevTextAlpha = bubbleTextPaint.alpha
        bubbleTextPaint.alpha = (prevTextAlpha * a).toInt().coerceIn(0, 255)
        if (!drewGpuCapsule) {
            if (hasBlurredWallpaper) {
                blurredWallpaperPaint.alpha = (255f * a).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(rect, radius, radius, blurredWallpaperPaint)
            }
            val prevBgAlpha = bubbleBgPaint.alpha
            val prevStrokeAlpha = bubbleStrokePaint.alpha
            val baseBgAlpha = if (hasBlurredWallpaper) {
                if (isNightTheme) 156 else 184
            } else {
                prevBgAlpha
            }
            bubbleBgPaint.alpha = (baseBgAlpha * a).toInt().coerceIn(0, 255)
            bubbleStrokePaint.alpha = (prevStrokeAlpha * a).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, radius, radius, bubbleBgPaint)
            canvas.drawRoundRect(rect, radius, radius, bubbleStrokePaint)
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
            bubbleBgPaint.color = Color.argb(226, 26, 30, 40)
            bubbleStrokePaint.color = Color.argb(82, 255, 255, 255)
            bubbleTextPaint.color = Color.WHITE
            fallbackTextPaint.color = Color.WHITE
            dotPaint.color = Color.argb(220, 255, 255, 255)
        } else {
            hoverHaloPaint.color = Color.argb(92, 255, 255, 255)
            bubbleBgPaint.color = Color.argb(236, 250, 252, 255)
            bubbleStrokePaint.color = Color.argb(110, 255, 255, 255)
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
        private const val RETURN_CROSSFADE_BAND = 0.06f
        private const val LANDING_FADE_END = 0.05f
        private const val HOVER_SCALE = 1.32f

        const val TRIGGER_SIDE_GUTTER_DP = 40f
        const val FAR_SIDE_MARGIN_DP = 32f

        fun iconGraphicRectFromCell(cellBounds: android.graphics.Rect): RectF {
            val cw = cellBounds.width().toFloat().coerceAtLeast(1f)
            val ch = cellBounds.height().toFloat().coerceAtLeast(1f)
            val size = min(cw * 0.712f, ch * 0.72f)
            val cx = cellBounds.exactCenterX()
            val top = cellBounds.top + ch * 0.059f
            return RectF(cx - size / 2f, top, cx + size / 2f, top + size)
        }

        /**
         * 按 HyperOS 4 原生网格规律从单格几何推导 `spanX × spanY` 大文件夹原位玻璃外框：
         * 左/右/顶/底严格对齐对应起止列的 1×1 图标外边缘，消除 2×2 (+15px) 与 2×1 (+7px) 原位跳变。
         */
        fun bigFolderBackdropRectFromSpan(
            cellBounds: android.graphics.Rect,
            spanX: Int,
            spanY: Int,
        ): RectF {
            val sx = spanX.coerceAtLeast(1)
            val sy = spanY.coerceAtLeast(1)
            val singleW = cellBounds.width().toFloat().coerceAtLeast(1f) / sx
            val singleH = cellBounds.height().toFloat().coerceAtLeast(1f) / sy
            val iconSize = min(singleW * 0.712f, singleH * 0.72f)
            val padX = ((singleW - iconSize) * 0.5f).coerceAtLeast(0f)
            val topOffset = singleH * 0.059f
            val left = cellBounds.left + padX
            val right = cellBounds.right - padX
            val top = cellBounds.top + topOffset
            val bottom = cellBounds.top + (sy - 1) * singleH + topOffset + iconSize
            return RectF(
                left,
                top,
                right.coerceAtLeast(left + 40f),
                bottom.coerceAtLeast(top + 40f),
            )
        }

        /**
         * 计算聚拢图标阵几何参数：
         *  - 触发侧留出 `44dp` 充足手指走廊（彻底避免边缘触发瞬间误选最靠边列图标，同时兼作 1:1 回退轨道）；
         *  - 对侧保证至少 `32dp` 安全留白，左右均有舒适呼吸区；
         *  - 独立列间距（`9.5dp`）与行间距（`11.5dp`），保证 1×1、2×1、2×2 外框严格对齐。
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
            val triggerMargin = TRIGGER_SIDE_GUTTER_DP * density
            val farMargin = FAR_SIDE_MARGIN_DP * density
            val bottomMargin = 66f * density
            val availW = (screenW - triggerMargin - farMargin).coerceAtLeast(180f * density)
            val maxClusterW = min(availW, min(screenW * 0.62f, 232f * density))
            val maxClusterH = screenH * 0.47f

            var colGap = 9.5f * density
            var rowGap = 11.5f * density
            var iconSize = ((maxClusterW - (safeCols - 1) * colGap) / safeCols).coerceIn(36f * density, 50f * density)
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
                (screenW - triggerMargin - clusterW).coerceAtLeast(farMargin)
            } else {
                triggerMargin.coerceAtMost((screenW - farMargin - clusterW).coerceAtLeast(triggerMargin))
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
