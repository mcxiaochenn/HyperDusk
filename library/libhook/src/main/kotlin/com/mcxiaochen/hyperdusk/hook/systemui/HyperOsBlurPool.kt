package com.mcxiaochen.hyperdusk.hook.systemui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * HyperOS 4 原生 SurfaceFlinger 多区域硬件实时高斯模糊池。
 *
 * 封装 `View#getViewRootImpl()` -> `ViewRootImpl#createBackgroundBlurDrawable()`
 * （底层经 `RenderNode.PositionUpdateListener` 帧号对齐同步派发
 * `SurfaceControl.Transaction#setBlurRegions`），按帧复用模糊槽位并自动清理未用区域，
 * 并在不支持该隐藏接口的设备上静默降级为普通毛玻璃填充。
 */
internal class HyperOsBlurPool(
    private val hostView: View,
) {

    private class BlurSlot(
        val drawable: Drawable,
        var visible: Boolean = false,
        var alpha: Int = -1,
        var blurRadius: Int = -1,
        var cornerRadius: Float = -1f,
        var left: Int = Int.MIN_VALUE,
        var top: Int = Int.MIN_VALUE,
        var right: Int = Int.MIN_VALUE,
        var bottom: Int = Int.MIN_VALUE,
    )

    private val slots = ArrayList<BlurSlot>(16)
    private var usedThisFrame: Int = 0
    private var boundViewRoot: Any? = null
    private var unavailable: Boolean = false
    private var loggedError: Boolean = false

    private var getViewRootImplMethod: Method? = null
    private var createBlurDrawableMethod: Method? = null
    private var setBlurRadiusMethod: Method? = null
    private var setCornerRadius4Method: Method? = null
    private var setColorMethod: Method? = null
    private var setRtAnimResendMethod: Method? = null

    fun beginFrame() {
        usedThisFrame = 0
    }

    /**
     * 在主 `Canvas` 的未缩放视口坐标系中提交一块硬件实时高斯模糊区域。
     * 返回 `true` 表示硬件模糊已生效，调用方可叠加密度更低的通透玻璃着色与流光细边。
     */
    fun drawBlurRegion(
        canvas: Canvas,
        rect: RectF,
        cornerRadiusPx: Float,
        blurRadiusPx: Int,
        alphaFloat: Float,
    ): Boolean {
        if (unavailable || !canvas.isHardwareAccelerated) return false
        val l = rect.left.roundToInt()
        val t = rect.top.roundToInt()
        val r = rect.right.roundToInt()
        val b = rect.bottom.roundToInt()
        if (r - l <= 2 || b - t <= 2) return false

        val clampedAlpha = (alphaFloat.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val clampedRadius = blurRadiusPx.coerceIn(0, MAX_BLUR_RADIUS_PX)
        if (clampedAlpha <= 0 || clampedRadius <= 0) return false

        val vri = resolveViewRootImpl() ?: return false
        if (vri !== boundViewRoot) {
            releaseAll()
            boundViewRoot = vri
        }

        val slot = obtainSlot(vri) ?: return false
        val corner = cornerRadiusPx.coerceAtLeast(0f)

        return try {
            // 严格顺序：先 visible + alpha 再 setBounds，确保 BackgroundBlurDrawable#updatePath 正常构建 mRectPath
            val becameVisible = !slot.visible || slot.alpha <= 0
            if (!slot.visible) {
                slot.drawable.setVisible(true, false)
                slot.visible = true
            }
            if (slot.alpha != clampedAlpha) {
                slot.drawable.alpha = clampedAlpha
                slot.alpha = clampedAlpha
            }
            if (slot.blurRadius != clampedRadius) {
                setBlurRadiusMethod?.invoke(slot.drawable, clampedRadius)
                slot.blurRadius = clampedRadius
            }
            if (abs(slot.cornerRadius - corner) >= 0.5f) {
                setCornerRadius4Method?.invoke(slot.drawable, corner, corner, corner, corner)
                slot.cornerRadius = corner
            }
            if (becameVisible || slot.left != l || slot.top != t || slot.right != r || slot.bottom != b) {
                slot.drawable.setBounds(l, t, r, b)
                slot.left = l
                slot.top = t
                slot.right = r
                slot.bottom = b
            }
            slot.drawable.draw(canvas)
            true
        } catch (t: Throwable) {
            markUnavailableOnce("drawBlurRegion failed", t)
            false
        }
    }

    /** 将本帧未使用的历史槽位立即从 `ViewRootImpl.mBlurRegionAggregator` 中摘除。 */
    fun endFrame() {
        for (i in usedThisFrame until slots.size) {
            hideSlot(slots[i])
        }
    }

    /** 窗口分离或舞台归零时彻底释放全部模糊槽位，防止 SurfaceFlinger 残留模糊块。 */
    fun releaseAll() {
        for (slot in slots) {
            hideSlot(slot)
        }
        slots.clear()
        usedThisFrame = 0
        boundViewRoot = null
    }

    private fun hideSlot(slot: BlurSlot) {
        if (!slot.visible && slot.alpha == 0) return
        try {
            if (slot.alpha != 0) {
                slot.drawable.alpha = 0
                slot.alpha = 0
            }
            if (slot.visible) {
                slot.drawable.setVisible(false, false)
                slot.visible = false
            }
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun resolveViewRootImpl(): Any? {
        if (getViewRootImplMethod == null) {
            getViewRootImplMethod = View::class.java.findMethodOrNull("getViewRootImpl")
            if (getViewRootImplMethod == null) {
                markUnavailableOnce("View#getViewRootImpl not found", null)
                return null
            }
        }
        return try {
            getViewRootImplMethod?.invoke(hostView)
        } catch (t: Throwable) {
            markUnavailableOnce("View#getViewRootImpl invoke failed", t)
            null
        }
    }

    private fun obtainSlot(viewRootImpl: Any): BlurSlot? {
        if (usedThisFrame < slots.size) {
            return slots[usedThisFrame++]
        }
        if (slots.size >= MAX_BLUR_SLOTS) return null
        val drawable = createBlurDrawable(viewRootImpl) ?: return null
        val slot = BlurSlot(drawable)
        slots.add(slot)
        usedThisFrame++
        return slot
    }

    private fun createBlurDrawable(viewRootImpl: Any): Drawable? {
        if (createBlurDrawableMethod == null) {
            createBlurDrawableMethod = viewRootImpl.javaClass.findMethodOrNull("createBackgroundBlurDrawable")
            if (createBlurDrawableMethod == null) {
                markUnavailableOnce("ViewRootImpl#createBackgroundBlurDrawable not found", null)
                return null
            }
        }
        return try {
            val dr = createBlurDrawableMethod?.invoke(viewRootImpl) as? Drawable ?: return null
            if (setBlurRadiusMethod == null) {
                val cls = dr.javaClass
                setBlurRadiusMethod = cls.findMethodOrNull("setBlurRadius", arrayOf(Int::class.javaPrimitiveType!!))
                setCornerRadius4Method = cls.findMethodOrNull(
                    "setCornerRadius",
                    arrayOf(
                        Float::class.javaPrimitiveType!!,
                        Float::class.javaPrimitiveType!!,
                        Float::class.javaPrimitiveType!!,
                        Float::class.javaPrimitiveType!!,
                    ),
                )
                setColorMethod = cls.findMethodOrNull("setColor", arrayOf(Int::class.javaPrimitiveType!!))
                setRtAnimResendMethod = cls.findMethodOrNull(
                    "setRtAnimResendEnabled",
                    arrayOf(Boolean::class.javaPrimitiveType!!),
                )
                if (setBlurRadiusMethod == null || setCornerRadius4Method == null) {
                    markUnavailableOnce("BackgroundBlurDrawable methods missing", null)
                    return null
                }
            }
            setColorMethod?.invoke(dr, Color.TRANSPARENT)
            setRtAnimResendMethod?.invoke(dr, true)
            dr.setVisible(false, false)
            dr.alpha = 0
            dr
        } catch (t: Throwable) {
            markUnavailableOnce("createBackgroundBlurDrawable failed", t)
            null
        }
    }

    private fun markUnavailableOnce(msg: String, error: Throwable?) {
        unavailable = true
        if (!loggedError) {
            loggedError = true
            Log.w(HyperDuskKeys.TAG, "icon_pulldown: HyperOsBlurPool fallback ($msg)", error)
        }
    }

    private companion object {
        const val MAX_BLUR_SLOTS = 28
        const val MAX_BLUR_RADIUS_PX = 200
    }
}
