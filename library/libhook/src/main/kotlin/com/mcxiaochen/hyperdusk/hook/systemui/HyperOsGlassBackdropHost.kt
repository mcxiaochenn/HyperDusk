package com.mcxiaochen.hyperdusk.hook.systemui

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Point
import android.graphics.RectF
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * HyperOS 4 原生透窗硬件液态玻璃（Pass-Window `MiBlur` + `MiGlass`）承载器。
 *
 * 严格对齐本机反编译 `framework.jar` / `SystemUI.apk`（`ViewRootImpl#recordMiBlurUsedStatus`、
 * `NotificationUtil#applyContainerViewBlur`、`KeyguardEditorHelper`）双层硬件材质管线：
 *  1. **Container（舞台根 `FrameLayout`）**：开启 `setPassWindowBlurEnabled(true)` +
 *     `setMiBackgroundBlurMode(1)` + `setMiBackgroundBlurRadius` + `setMiGlassBlurRadius`，
 *     由 SurfaceFlinger 直接捕获底层实时壁纸纹理；
 *  2. **Element（池化子 `View`）**：每个 2×2 / 2×1 大文件夹、1×1 小文件夹与顶部应用名胶囊
 *     对应一个硬件子 View，启用 `setSmoothCornerEnabled(true)`、`setMiViewBlurMode(1)`、
 *     `setMiBackgroundBlendColors`、`setMiGlass(float[42])`、`setMiViewMaterialType(1)` 与 `setMiShadow`；
 *  3. **三层自动降级**：`NATIVE_MIGLASS` -> `NATIVE_MIBLUR` -> `CANVAS_FALLBACK`。
 */
internal class HyperOsGlassBackdropHost(
    private val container: FrameLayout,
) {

    enum class Tier { NATIVE_MIGLASS, NATIVE_MIBLUR, CANVAS_FALLBACK }

    enum class Kind { BIG_FOLDER, SMALL_FOLDER, LABEL_BUBBLE }

    private val density = container.resources.displayMetrics.density
    private val slots = ArrayList<GlassSlot>(20)
    private var usedThisFrame: Int = 0
    private var containerBlurActive: Boolean = false
    private var lastIsNight: Boolean = false
    private var loggedInitTier: Boolean = false

    val activeTier: Tier

    private val setPassWindowBlurMethod: Method?
    private val setMiBgBlurModeMethod: Method?
    private val setMiBgBlurRadiusMethod: Method?
    private val setMiViewBlurModeMethod: Method?
    private val setMiBgBlendColorsMethod: Method?
    private val clearMiBgBlendColorMethod: Method?
    private val setMiGlassMethod: Method?
    private val setMiViewMaterialTypeMethod: Method?
    private val setMiGlassBlurRadiusMethod: Method?
    private val setMiGlassSdfMaxSizeMethod: Method?
    private val setSmoothCornerMethod: Method?
    private val setMiShadow5Method: Method?

    init {
        val viewCls = View::class.java
        val intType = Int::class.javaPrimitiveType!!
        val floatType = Float::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!

        setPassWindowBlurMethod = viewCls.findMethodOrNull("setPassWindowBlurEnabled", arrayOf(boolType))
        setMiBgBlurModeMethod = viewCls.findMethodOrNull("setMiBackgroundBlurMode", arrayOf(intType))
        setMiBgBlurRadiusMethod = viewCls.findMethodOrNull("setMiBackgroundBlurRadius", arrayOf(intType))
        setMiViewBlurModeMethod = viewCls.findMethodOrNull("setMiViewBlurMode", arrayOf(intType))
        setMiBgBlendColorsMethod = viewCls.findMethodOrNull("setMiBackgroundBlendColors", arrayOf(ArrayList::class.java))
        clearMiBgBlendColorMethod = viewCls.findMethodOrNull("clearMiBackgroundBlendColor")
        setMiGlassMethod = viewCls.findMethodOrNull("setMiGlass", arrayOf(FloatArray::class.java))
        setMiViewMaterialTypeMethod = viewCls.findMethodOrNull("setMiViewMaterialType", arrayOf(intType))
        setMiGlassBlurRadiusMethod = viewCls.findMethodOrNull("setMiGlassBlurRadius", arrayOf(intType, intType))
        setMiGlassSdfMaxSizeMethod = viewCls.findMethodOrNull("setMiGlassSdfMaxSize", arrayOf(floatType, floatType))
        setSmoothCornerMethod = viewCls.findMethodOrNull("setSmoothCornerEnabled", arrayOf(boolType))
        setMiShadow5Method = viewCls.findMethodOrNull(
            "setMiShadow",
            arrayOf(intType, floatType, floatType, floatType, floatType),
        )

        val hasMiBlur = setPassWindowBlurMethod != null &&
            setMiBgBlurModeMethod != null &&
            setMiBgBlurRadiusMethod != null &&
            setMiViewBlurModeMethod != null
        val hasMiGlass = hasMiBlur &&
            setMiGlassMethod != null &&
            setMiViewMaterialTypeMethod != null

        activeTier = when {
            hasMiGlass -> Tier.NATIVE_MIGLASS
            hasMiBlur -> Tier.NATIVE_MIBLUR
            else -> Tier.CANVAS_FALLBACK
        }
    }

    fun isHardwareGlassActive(): Boolean = activeTier != Tier.CANVAS_FALLBACK

    fun onAttachedToWindow() {
        if (!isHardwareGlassActive()) return
        enableContainerBlur()
    }

    fun onDetachedFromWindow() {
        releaseAll()
    }

    fun beginFrame(isNightTheme: Boolean) {
        usedThisFrame = 0
        lastIsNight = isNightTheme
        if (!isHardwareGlassActive()) return
        if (!containerBlurActive && container.isAttachedToWindow) {
            enableContainerBlur()
        }
    }

    /**
     * 为当前帧注册/更新一块硬件液态玻璃区域（位于容器根坐标系中，零 `requestLayout` 120fps 锁帧）。
     * 返回 `true` 表示硬件液态玻璃或硬件透窗毛玻璃已承接，Canvas 层无需再画模拟白膜底色。
     */
    fun updateGlassRegion(
        rect: RectF,
        cornerRadiusPx: Float,
        alphaFloat: Float,
        kind: Kind,
        isNightTheme: Boolean,
    ): Boolean {
        if (!isHardwareGlassActive() || !container.isAttachedToWindow) return false
        val w = rect.width().roundToInt()
        val h = rect.height().roundToInt()
        val a = alphaFloat.coerceIn(0f, 1f)
        if (w <= 4 || h <= 4 || a <= 0.01f) return false

        val slot = obtainSlot() ?: return false
        val view = slot.view

        if (!slot.active) {
            slot.active = true
            invokeSafe(setMiViewBlurModeMethod, view, 1)
        }

        // 仅在主题或材质类型变化时重新下发 Blend / MiGlass / Shadow 参数，热路径零分配
        if (slot.kind != kind || slot.isNight != isNightTheme || !slot.styleApplied) {
            applySlotStyle(slot, kind, isNightTheme)
        }

        // 圆角变化超过 0.5px 时更新 Outline（不触发 layout）
        if (abs(slot.cornerRadiusPx - cornerRadiusPx) >= 0.5f) {
            slot.cornerRadiusPx = cornerRadiusPx
            view.cornerRadiusPx = cornerRadiusPx
            view.invalidateOutline()
        }

        // 尺寸变化时直接同步 layout bounds + SDF 最大尺寸，不触发父容器 requestLayout
        if (slot.widthPx != w || slot.heightPx != h) {
            slot.widthPx = w
            slot.heightPx = h
            view.layout(0, 0, w, h)
            if (activeTier == Tier.NATIVE_MIGLASS) {
                invokeSafe(setMiGlassSdfMaxSizeMethod, view, w.toFloat(), h.toFloat())
            }
        }

        // 亚像素平滑位移与透明度联动
        view.translationX = rect.left
        view.translationY = rect.top
        view.alpha = a
        return true
    }

    /** 隐藏本帧未使用的槽位，解除其 `mMiBlurElements` 占用但不移出视图树（零重排）。 */
    fun endFrame() {
        for (i in usedThisFrame until slots.size) {
            deactivateSlot(slots[i])
        }
    }

    /** 舞台退出或窗口分离时彻底释放容器透窗纹理与全部子槽位。 */
    fun releaseAll() {
        for (slot in slots) {
            deactivateSlot(slot)
        }
        usedThisFrame = 0
        disableContainerBlur()
    }

    private fun enableContainerBlur() {
        val blurRadiusPx = (CONTAINER_BLUR_DP * density).roundToInt().coerceIn(40, 220)
        invokeSafe(setMiBgBlurRadiusMethod, container, blurRadiusPx)
        if (activeTier == Tier.NATIVE_MIGLASS) {
            invokeSafe(setMiGlassBlurRadiusMethod, container, GLASS_SMALL_BLUR_PX, GLASS_BIG_BLUR_PX)
        }
        invokeSafe(setMiBgBlurModeMethod, container, 1)
        val passOk = (invokeSafe(setPassWindowBlurMethod, container, true) as? Boolean) ?: true
        containerBlurActive = true
        if (!loggedInitTier) {
            loggedInitTier = true
            Log.i(
                HyperDuskKeys.TAG,
                "icon_pulldown: HyperOsGlassBackdropHost ready (tier=$activeTier, passWindowBlur=$passOk, radiusPx=$blurRadiusPx)",
            )
        }
    }

    private fun disableContainerBlur() {
        if (!containerBlurActive) return
        containerBlurActive = false
        invokeSafe(setPassWindowBlurMethod, container, false)
        invokeSafe(setMiBgBlurModeMethod, container, 0)
        if (activeTier == Tier.NATIVE_MIGLASS) {
            invokeSafe(setMiGlassBlurRadiusMethod, container, 0, 0)
        }
    }

    private fun obtainSlot(): GlassSlot? {
        if (usedThisFrame < slots.size) {
            return slots[usedThisFrame++]
        }
        if (slots.size >= MAX_SLOTS) return null
        val view = GlassBackdropView(container.context).apply {
            alpha = 0f
            translationX = OFF_SCREEN_X
            translationY = 0f
            background = null
            clipToOutline = true
        }
        invokeSafe(setSmoothCornerMethod, view, true)
        // 永远插在顶层 IconPullDownStageView 之前，确保玻璃底框位于图标下方
        val insertIndex = (container.childCount - 1).coerceAtLeast(0)
        container.addView(view, insertIndex, FrameLayout.LayoutParams(1, 1))
        val slot = GlassSlot(view)
        slots.add(slot)
        usedThisFrame++
        return slot
    }

    private fun applySlotStyle(slot: GlassSlot, kind: Kind, isNightTheme: Boolean) {
        val view = slot.view
        slot.kind = kind
        slot.isNight = isNightTheme
        slot.styleApplied = true

        // 1. 硬件颜色混合层（采用反编译 ColorBlendToken / BlendModeToken 核实的官方模式常量）
        val blendPoints = buildBlendPoints(kind, isNightTheme)
        invokeSafe(setMiBgBlendColorsMethod, view, blendPoints)

        // 2. 硬件仿生液态玻璃着色器（选项 A：原生 42 维 MiGlass 参数）
        if (activeTier == Tier.NATIVE_MIGLASS) {
            val params = selectGlassParams(kind, isNightTheme)
            invokeSafe(setMiGlassMethod, view, params)
            invokeSafe(setMiViewMaterialTypeMethod, view, 1)
            invokeSafe(setMiGlassBlurRadiusMethod, view, GLASS_SMALL_BLUR_PX, GLASS_BIG_BLUR_PX)
        }

        // 3. 柔和硬件环境阴影
        val shadowAlpha = when (kind) {
            Kind.BIG_FOLDER -> if (isNightTheme) 56 else 40
            Kind.SMALL_FOLDER -> if (isNightTheme) 48 else 32
            Kind.LABEL_BUBBLE -> if (isNightTheme) 64 else 42
        }
        val shadowOffsetY = (if (kind == Kind.BIG_FOLDER) 3.0f else 2.0f) * density
        val shadowRadius = (if (kind == Kind.BIG_FOLDER) 14.0f else 10.0f) * density
        invokeSafe(
            setMiShadow5Method,
            view,
            Color.argb(shadowAlpha, 0, 0, 0),
            0f,
            shadowOffsetY,
            shadowRadius,
            1.0f,
        )
    }

    private fun deactivateSlot(slot: GlassSlot) {
        val view = slot.view
        if (slot.active) {
            slot.active = false
            invokeSafe(setMiViewBlurModeMethod, view, 0)
            invokeSafe(clearMiBgBlendColorMethod, view)
            if (activeTier == Tier.NATIVE_MIGLASS) {
                invokeSafe(setMiViewMaterialTypeMethod, view, 0)
                invokeSafe(setMiGlassMethod, view, ZERO_GLASS_PARAMS)
            }
            slot.styleApplied = false
        }
        if (view.alpha != 0f) {
            view.alpha = 0f
        }
        if (view.translationX != OFF_SCREEN_X) {
            view.translationX = OFF_SCREEN_X
        }
    }

    private fun buildBlendPoints(kind: Kind, isNightTheme: Boolean): ArrayList<Point> {
        val list = ArrayList<Point>(3)
        when (kind) {
            Kind.BIG_FOLDER, Kind.SMALL_FOLDER -> {
                if (isNightTheme) {
                    // 深邃磨砂暗玻璃（对齐 ColorBlendToken.Pured_Thin_Glass_Dark）
                    list.add(Point(0x28000000, BLEND_PLUS_DARKER))
                    list.add(Point(0x523C3C42, BLEND_LUMINOSITY))
                    list.add(Point(0x3624262E, BLEND_SRC_OVER))
                } else {
                    // 原生 HyperOS 4 桌面亮/暖壁纸中性霜化玻璃：适度压暗保护图标对比度，杜绝白膜泛白
                    list.add(Point(0x22000000, BLEND_PLUS_DARKER))
                    list.add(Point(0x26FFFFFF, BLEND_SOFT_LIGHT))
                    list.add(Point(0x1E1C1E26, BLEND_SRC_OVER))
                }
            }

            Kind.LABEL_BUBBLE -> {
                if (isNightTheme) {
                    list.add(Point(0x24000000, BLEND_PLUS_DARKER))
                    list.add(Point(0xA41C202A.toInt(), BLEND_SRC_OVER))
                } else {
                    list.add(Point(0x12000000, BLEND_PLUS_DARKER))
                    list.add(Point(0xC2F8FAFF.toInt(), BLEND_SRC_OVER))
                }
            }
        }
        return list
    }

    private fun selectGlassParams(kind: Kind, isNightTheme: Boolean): FloatArray = when (kind) {
        Kind.BIG_FOLDER -> if (isNightTheme) GLASS_FOLDER_DARK else GLASS_FOLDER_LIGHT
        Kind.SMALL_FOLDER -> if (isNightTheme) GLASS_SMALL_FOLDER_DARK else GLASS_SMALL_FOLDER_LIGHT
        Kind.LABEL_BUBBLE -> if (isNightTheme) GLASS_FOLDER_DARK else GLASS_BUBBLE_LIGHT
    }

    private fun invokeSafe(method: Method?, target: Any, vararg args: Any?): Any? {
        if (method == null) return null
        return try {
            method.invoke(target, *args)
        } catch (_: Throwable) {
            null
        }
    }

    private class GlassSlot(
        val view: GlassBackdropView,
        var active: Boolean = false,
        var styleApplied: Boolean = false,
        var kind: Kind = Kind.BIG_FOLDER,
        var isNight: Boolean = false,
        var cornerRadiusPx: Float = -1f,
        var widthPx: Int = -1,
        var heightPx: Int = -1,
    )

    private class GlassBackdropView(context: Context) : View(context) {
        var cornerRadiusPx: Float = 0f

        init {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val w = view.width
                    val h = view.height
                    if (w > 0 && h > 0) {
                        val r = cornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
                        outline.setRoundRect(0, 0, w, h, r)
                    } else {
                        outline.setEmpty()
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_SLOTS = 24
        const val OFF_SCREEN_X = -10000f

        // 透窗模糊主半径（约 36dp -> 108px@3x）与官方 GlassToken 双半径
        const val CONTAINER_BLUR_DP = 36f
        const val GLASS_SMALL_BLUR_PX = 36
        const val GLASS_BIG_BLUR_PX = 500

        // 反编译 BlendModeToken.java 核实的 HyperOS 4 混合模式常量
        const val BLEND_SRC_OVER = 3
        const val BLEND_SOFT_LIGHT = 21
        const val BLEND_LUMINOSITY = 28
        const val BLEND_PLUS_DARKER = 120

        val ZERO_GLASS_PARAMS = FloatArray(42)

        /**
         * HyperOS 4 亮色主题桌面大文件夹液态玻璃（对齐 `GlassToken.java` 42 维结构）：
         * 柔和暗化保护 + 饱满光学边缘折射 + 左上/右下自然镜面高光。
         */
        val GLASS_FOLDER_LIGHT = floatArrayOf(
            0.48f, 1.0f, 0.0f, 1.0f,       // blend.luminanceValues[0..3]
            0.22f,                         // blend.luminanceAmount
            1.55f,                         // blend.saturation
            0.05f,                         // blend.brightness
            0.26f,                         // blend.darker（亮壁纸自适应微压暗，还原图 1 质感）
            0.55f, 1.0f,                   // blend.darkerRange[0..1]
            0.04f,                         // inner.bottom
            0.08f, 0.08f, 0.08f, 0.30f,    // inner.color (RGBA)
            0.12f,                         // inner.colorWhite
            0.35f,                         // inner.colorMix
            1.25f,                         // inner.colorPow
            1.0f,                          // inner.enable
            56.0f,                         // shape.edge
            3.8f,                          // shape.edgePow
            68.0f,                         // shape.thickness
            600.0f,                        // shape.reflectOffset
            1.35f,                         // reflect.lighten
            0.82f,                         // reflect.strength
            -0.4f, 0.6f, -0.8f,            // directionalLight.dir[0..2]
            1.45f,                         // directionalLight.bottom
            0.85f,                         // directionalLight.colorWhite
            1.25f,                         // directionalLight.colorMix
            1.08f,                         // directionalLight.colorPow
            2.2f,                          // refract.ior
            0.0f, 0.0f, 0.0f,              // blurBg (sat, bright, burn)
            0.0f, 0.0f, 0.0f, 0.0f,        // reserved
            0.0f, 0.0f,                    // mask.pressRingStrength
        )

        /** 1×1 小文件夹：更薄的光学折射边（`edge=42`），避免小尺寸边缘过粗。 */
        val GLASS_SMALL_FOLDER_LIGHT = floatArrayOf(
            0.48f, 1.0f, 0.0f, 1.0f,
            0.22f, 1.55f, 0.05f, 0.28f, 0.55f, 1.0f,
            0.04f, 0.08f, 0.08f, 0.08f, 0.34f, 0.10f, 0.35f, 1.25f, 1.0f,
            42.0f, 3.8f, 52.0f, 600.0f,
            1.30f, 0.78f,
            -0.4f, 0.6f, -0.8f, 1.40f, 0.80f, 1.20f, 1.06f,
            1.8f,
            0.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 0.0f,
        )

        /** 暗色主题大文件夹（对齐官方 `HeadsUpNotificationGlassDarkEffect`）。 */
        val GLASS_FOLDER_DARK = floatArrayOf(
            0.8f, 1.0f, 0.0f, 1.0f,
            0.20f, 1.9f, 0.12f, 0.16f, 0.6f, 1.0f,
            0.02f, 0.14f, 0.14f, 0.16f, 0.56f, 0.0f, 0.22f, 1.2f, 1.0f,
            60.0f, 3.8f, 74.0f, 600.0f,
            1.15f, 0.82f,
            -0.4f, 0.6f, -0.8f, 1.55f, 0.95f, 0.90f, 1.12f,
            2.4f,
            0.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 0.0f,
        )

        /** 暗色主题 1×1 小文件夹。 */
        val GLASS_SMALL_FOLDER_DARK = floatArrayOf(
            0.8f, 1.0f, 0.0f, 1.0f,
            0.20f, 1.9f, 0.12f, 0.18f, 0.6f, 1.0f,
            0.02f, 0.14f, 0.14f, 0.16f, 0.60f, 0.0f, 0.22f, 1.2f, 1.0f,
            44.0f, 3.8f, 54.0f, 600.0f,
            1.10f, 0.78f,
            -0.4f, 0.6f, -0.8f, 1.45f, 0.90f, 0.88f, 1.10f,
            1.9f,
            0.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 0.0f,
        )

        /** 亮色顶部应用名胶囊（对齐官方 `GlassToken.Glass_Common_Small_Thin`）。 */
        val GLASS_BUBBLE_LIGHT = floatArrayOf(
            0.5f, 1.0f, 0.0f, 1.0f,
            0.20f, 2.0f, 0.24f, 0.20f, 0.6f, 0.8f,
            0.05f, 1.0f, 1.0f, 1.0f, 0.18f, 0.0f, 0.4f, 1.5f, 1.0f,
            48.0f, 4.0f, 58.0f, 600.0f,
            1.8f, 0.6f,
            -0.4f, 0.6f, -0.8f, 1.4f, 0.8f, 1.35f, 1.0f,
            1.5f,
            0.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 0.0f,
        )
    }
}
