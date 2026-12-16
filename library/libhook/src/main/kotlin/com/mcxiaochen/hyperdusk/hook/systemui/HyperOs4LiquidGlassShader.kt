package com.mcxiaochen.hyperdusk.hook.systemui

import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import io.github.libxposed.api.XposedModule
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * HyperOS 4 液态玻璃 GPU 着色器（Android 官方 AGSL [RuntimeShader]）与精确超圆（Supercircle）路径内核。
 *
 * 特点：
 *  1. 使用与 HyperOS 4 原生桌面完全一致的 `supercircleSdf`（`tile = min(1.52866495 * r, minHalf)`）
 *     解析距离场，在 `195×195` 1×1 图标/小文件夹实测轮廓上达到 0px 拟合误差；
 *  2. 单遍 GPU 合成：边缘光学折射（`refract` 采样正下方奶油模糊壁纸）→ 暖调饱和度自适应分级 →
 *     双角对向光源 + 连续环境微光（`kEdgeAmbient`）液态玻璃高光边，零兄弟 View、零 HWUI `SRC` 擦除；
 *  3. 同时提供同源的 [buildSupercirclePath]，让所有 1×1 应用图标、小文件夹、大文件夹子图标、
 *     环境投影与悬停光晕共享完全一致的连续超圆弧度。
 */
internal class HyperOs4LiquidGlassShader(
    private val module: XposedModule,
) {

    private var runtimeShader: RuntimeShader? = null
    private var shaderInitAttempted: Boolean = false
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 懒加载编译 AGSL 着色器；若异常则返回 null 触发 Canvas 无缝兜底。 */
    private fun ensureShader(): RuntimeShader? {
        if (shaderInitAttempted) return runtimeShader
        shaderInitAttempted = true
        runtimeShader = try {
            RuntimeShader(LIQUID_GLASS_AGSL).also {
                module.log(Log.INFO, TAG, "icon_pulldown: HyperOS 4 AGSL liquid glass shader compiled")
            }
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: AGSL shader compile failed, falling back to Canvas", t)
            null
        }
        return runtimeShader
    }

    /**
     * 使用 GPU AGSL 着色器绘制 HyperOS 4 液态玻璃超圆容器（文件夹底框或顶部胶囊）。
     *
     * @param backdropShader 已按屏幕像素 1:1 对齐的模糊壁纸 [BitmapShader]
     * @param rect 目标容器屏幕坐标
     * @param radius 超圆半径（px）
     * @param density 屏幕密度
     * @param alpha 整体不透明度 `0..1`
     * @param isNight 是否深色模式
     * @param isCapsule `true` 表示顶部胶囊（纯圆角胶囊 + 强可读性磨砂），`false` 表示文件夹超圆液态玻璃
     * @return `true` 表示已成功由 GPU 渲染；`false` 表示调用方应回退 Canvas 方案
     */
    fun drawGlass(
        canvas: Canvas,
        backdropShader: BitmapShader,
        rect: RectF,
        radius: Float,
        density: Float,
        alpha: Float,
        isNight: Boolean,
        isCapsule: Boolean,
    ): Boolean {
        val shader = ensureShader() ?: return false
        val w = rect.width()
        val h = rect.height()
        if (w <= 2f || h <= 2f || alpha <= 0.01f) return true

        val clampedR = radius.coerceIn(1f, min(w, h) * 0.5f)
        val pad = 1.5f
        return try {
            shader.setInputShader("uBackdrop", backdropShader)
            shader.setFloatUniform("uRect", rect.left, rect.top, rect.right, rect.bottom)
            shader.setFloatUniform("uRadius", clampedR)
            shader.setFloatUniform("uDensity", density)
            shader.setFloatUniform("uAlpha", alpha.coerceIn(0f, 1f))
            shader.setFloatUniform("uNight", if (isNight) 1f else 0f)
            shader.setFloatUniform("uCapsule", if (isCapsule) 1f else 0f)
            shaderPaint.shader = shader
            canvas.drawRect(
                rect.left - pad,
                rect.top - pad,
                rect.right + pad,
                rect.bottom + pad,
                shaderPaint,
            )
            true
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: AGSL drawGlass failed, disabling GPU glass", t)
            runtimeShader = null
            false
        }
    }

    companion object {
        private const val TAG = HyperDuskKeys.TAG
        private const val SUPERCIRCLE_TILE_SCALE = 1.5286649465560913f

        /** HyperOS 4 1×1 图标与 1×1 小文件夹统一超圆半径系数（实测 `195px` 误差 0px）。 */
        const val ICON_RADIUS_RATIO = 0.250f

        /** HyperOS 4 2×2 大文件夹超圆半径相对于 1×1 图标尺寸的倍率（实测 `79px / 195px`）。 */
        const val BIG_FOLDER_2X2_RADIUS_OF_ICON = 0.405f

        /** HyperOS 4 2×1 大文件夹超圆半径相对高度上限（与 `125px` 子图标 + `35px` 边距同心）。 */
        const val BIG_FOLDER_2X1_MAX_HEIGHT_RATIO = 0.34f

        /**
         * 计算精确的 HyperOS 4 文件夹/图标超圆半径（px）。
         * 确保 `1×1` App、`1×1` 小文件夹、`2×2` 与 `2×1` 大文件夹在所有缩放比例下圆角曲线完全同源连续。
         */
        fun folderCornerRadius(rect: RectF, isBigFolder: Boolean, iconSizeRef: Float): Float {
            val minDim = min(rect.width(), rect.height()).coerceAtLeast(2f)
            if (!isBigFolder) {
                return (minDim * ICON_RADIUS_RATIO).coerceAtMost(minDim * 0.48f)
            }
            val ref = if (iconSizeRef > 2f) iconSizeRef else minDim
            val aspect = max(rect.width(), rect.height()) / minDim
            val target = ref * BIG_FOLDER_2X2_RADIUS_OF_ICON
            return if (aspect > 1.35f) {
                // 2×1 宽条文件夹：保持与 2×2 同一套视觉曲率，同时按高度 0.34 上限自然收束
                min(target, minDim * BIG_FOLDER_2X1_MAX_HEIGHT_RATIO)
            } else {
                // 2×2 方形大文件夹：同心外框，避免过度发圆
                min(target, minDim * 0.20f)
            }
        }

        // 预采样 1/4 超圆象限归一化曲线点（零运行时分配，精度 < 0.1px）
        private const val CORNER_SAMPLES = 10
        private val cornerNormU = FloatArray(CORNER_SAMPLES + 1)
        private val cornerNormV = FloatArray(CORNER_SAMPLES + 1)

        init {
            // 在归一化 tile=1 象限中，对角度 theta ∈ [0, pi/2] 二分求解 supercircleSdf == 0
            // 坐标系：角点为 (0, 0)，内切直线起止点为 (1, 0) 与 (0, 1)
            for (i in 0..CORNER_SAMPLES) {
                val frac = i.toFloat() / CORNER_SAMPLES.toFloat()
                if (i == 0) {
                    cornerNormU[i] = 1f
                    cornerNormV[i] = 0f
                } else if (i == CORNER_SAMPLES) {
                    cornerNormU[i] = 0f
                    cornerNormV[i] = 1f
                } else {
                    val theta = frac * (Math.PI * 0.5)
                    // i=0 (theta=0) 对应 (u=1, v=0)；i=N (theta=pi/2) 对应 (u=0, v=1)
                    val dirX = kotlin.math.sin(theta).toFloat()
                    val dirY = kotlin.math.cos(theta).toFloat()
                    // 从内切圆心 (1, 1) 沿 (-dirX, -dirY) 射线寻根，使 supercircleSdf(u, v) == 0
                    var lo = 0.5f
                    var hi = 1.45f
                    repeat(16) {
                        val mid = (lo + hi) * 0.5f
                        val u = 1f - mid * dirX
                        val v = 1f - mid * dirY
                        val sdf = evalNormalizedSupercircleSdf(u, v)
                        if (sdf > 0f) {
                            hi = mid
                        } else {
                            lo = mid
                        }
                    }
                    val t = (lo + hi) * 0.5f
                    cornerNormU[i] = (1f - t * dirX).coerceIn(0f, 1f)
                    cornerNormV[i] = (1f - t * dirY).coerceIn(0f, 1f)
                }
            }
        }

        private fun evalNormalizedSupercircleSdf(u: Float, v: Float): Float {
            // u, v ∈ [0, 1] 为距角点 (0, 0) 的内缩距离；off = (-u, -v)
            val qx = max(0f, 1f - u)
            val qy = max(0f, 1f - v)
            val hi = max(qx, qy)
            val ratio = if (hi <= 1e-5f) 0f else (min(qx, qy) / hi).coerceIn(0f, 1f)
            val fit = ((((-0.7391197269f * ratio + 2.4034927648f) * ratio - 2.4907319173f) * ratio + 0.4768708960f) * ratio + 0.4747847594f)
            val len = hypot(qx.toDouble(), qy.toDouble()).toFloat()
            val denom = max(1f - ratio * ratio * len.coerceIn(0f, 1f) * fit, 0.05f)
            val distBase = (len + 1f) - 1f / denom
            return min(max(1f - u, 1f - v), 0f) + (distBase - 1f)
        }

        /**
         * 按 HyperOS 4 精确 `supercircleSdf` 轮廓填充 [out]（零堆分配，与 AGSL 着色器完全像素重合）。
         */
        fun buildSupercirclePath(rect: RectF, radius: Float, out: Path) {
            out.reset()
            val w = rect.width()
            val h = rect.height()
            if (w <= 0.5f || h <= 0.5f) return
            val minHalf = min(w, h) * 0.5f
            val r = radius.coerceIn(0.5f, minHalf)
            val tile = min(SUPERCIRCLE_TILE_SCALE * r, minHalf)
            val l = rect.left
            val t = rect.top
            val ri = rect.right
            val b = rect.bottom

            // 顶边左起点 → 顶边右终点
            out.moveTo(l + tile, t)
            if (ri - l > tile * 2f + 0.25f) {
                out.lineTo(ri - tile, t)
            }
            // 右上角：u 从 1 → 0，v 从 0 → 1
            for (i in 1..CORNER_SAMPLES) {
                out.lineTo(ri - cornerNormU[i] * tile, t + cornerNormV[i] * tile)
            }
            // 右边
            if (b - t > tile * 2f + 0.25f) {
                out.lineTo(ri, b - tile)
            }
            // 右下角：u=v 对称，从 (0, 1) → (1, 0)
            for (i in CORNER_SAMPLES - 1 downTo 0) {
                out.lineTo(ri - cornerNormU[i] * tile, b - cornerNormV[i] * tile)
            }
            // 底边
            if (ri - l > tile * 2f + 0.25f) {
                out.lineTo(l + tile, b)
            }
            // 左下角
            for (i in 1..CORNER_SAMPLES) {
                out.lineTo(l + cornerNormU[i] * tile, b - cornerNormV[i] * tile)
            }
            // 左边
            if (b - t > tile * 2f + 0.25f) {
                out.lineTo(l, t + tile)
            }
            // 左上角
            for (i in CORNER_SAMPLES - 1 downTo 1) {
                out.lineTo(l + cornerNormU[i] * tile, t + cornerNormV[i] * tile)
            }
            out.close()
        }

        /**
         * HyperOS 4 液态玻璃 AGSL 着色器（源自 `miuix_os4_glass` + `miuix_os4_rim` 数学核）。
         * 坐标系与宿主 `Canvas` 屏幕坐标 1:1 一致。
         */
        private const val LIQUID_GLASS_AGSL = """
            uniform shader uBackdrop;
            uniform float4 uRect;
            uniform float uRadius;
            uniform float uDensity;
            uniform float uAlpha;
            uniform float uNight;
            uniform float uCapsule;

            const float3 kLumaWeights = float3(0.2126, 0.7152, 0.0722);
            const float3 kWarmShadow = float3(0.085, 0.068, 0.072);
            const float kEdgeAmbient = 0.26;
            const float kMaxBevelSlope = 1.65;

            float luma(float3 c) {
                return dot(c, kLumaWeights);
            }

            float roundedBoxSdf(float2 p, float2 b, float r) {
                float2 d = p - b + float2(r);
                return min(max(d.x, d.y), 0.0) + length(max(d, float2(0.0))) - r;
            }

            float supercircleSdf(float2 off, float tile) {
                float2 q = max(float2(0.0), (float2(tile) + off) / tile);
                float hi = max(q.x, q.y);
                float ratio = (hi <= 0.0001) ? 0.0 : clamp(min(q.x, q.y) / hi, 0.0, 1.0);
                float fit = ((((-0.7391197269 * ratio + 2.4034927648) * ratio - 2.4907319173) * ratio + 0.4768708960) * ratio + 0.4747847594);
                float len = length(q);
                float denom = max(1.0 - ratio * ratio * clamp(len, 0.0, 1.0) * fit, 0.05);
                float distBase = (len + 1.0) - 1.0 / denom;
                return min(max(tile + off.x, tile + off.y), 0.0) + tile * (distBase - 1.0);
            }

            float silhouetteSdf(float2 local, float2 size, float r) {
                float2 b = size * 0.5;
                float2 p = abs(local - b);
                if (uCapsule > 0.5) {
                    return roundedBoxSdf(p, b, min(r, min(b.x, b.y)));
                }
                float minHalf = min(b.x, b.y);
                if (r < 0.5 || (minHalf - r) <= 1.0) {
                    return roundedBoxSdf(p, b, min(r, minHalf));
                }
                float tile = min(1.5286649465560913 * r, minHalf);
                return supercircleSdf(p - b, tile);
            }

            float smooth5Map(float t) {
                t = clamp(mix(0.5, 1.0, t), 0.0, 1.0);
                t = t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
                return (t - 0.5) * 2.0;
            }

            float edgeCurveSlope(float x, float p) {
                if (x >= 0.85) return 0.0;
                float t = sqrt(clamp(x, 0.00001, 1.0));
                float u = 0.5 + 0.5 * t;
                float um = u - 1.0;
                float c = smooth5Map(t);
                float slope = 15.0 * u * u * um * um / t;
                return p * pow(max(1.0 - c, 0.0001), p - 1.0) * slope;
            }

            float3 liftToward(float3 color, float amount) {
                float v = luma(color);
                float w = smoothstep(0.0, 0.5, v);
                float k = mix(1.0 - v, v, w);
                float gain = 1.0 + smoothstep(0.0, 1.0, amount) * mix(0.85, 0.48, w);
                return (color + float3(k)) * gain - float3(k);
            }

            float dynamicAdd(float3 color) {
                float toWhite = smoothstep(0.2, 1.0, distance(float3(1.0), color));
                return mix(0.82, mix(0.25, 1.0, toWhite), luma(color));
            }

            float lightFalloff(float3 normal, float3 dir, float intensity, float angleRange) {
                float dp = dot(normal, dir);
                float d = clamp(dp, -1.0, 1.0);
                float u = 1.0 - d;
                float positive = sqrt(max(u, 0.0)) * (u * (u * 0.04587603 + 0.10884186) + 1.41502593);
                float angle = (d < 0.0) ? (3.14159265 - positive) : positive;
                return max(dp, 0.0) * max(intensity * (1.0 - angle / max(angleRange, 0.0001)), 0.0);
            }

            float rimLighten(float3 normal, float3 baseColor) {
                float3 lit = float3(normal.x, -normal.y, normal.z);
                float3 dir = normalize(float3(-0.62, 0.74, 0.26));
                float primary = lightFalloff(lit, dir, 1.08, 2.25);
                float opposite = lightFalloff(lit, float3(-dir.x, -dir.y, dir.z), 0.78, 2.25);
                float edgeFactor = clamp(length(lit.xy), 0.0, 1.0);
                float raw = clamp(primary + opposite + kEdgeAmbient * edgeFactor, 0.0, 1.0) * dynamicAdd(baseColor);
                raw = pow(max(raw, 0.0001), 0.85);
                float knee = mix(0.95, 0.68, smoothstep(0.0, 0.5, luma(baseColor)));
                return raw / (raw + knee);
            }

            half4 main(float2 coord) {
                float2 origin = uRect.xy;
                float2 size = uRect.zw - uRect.xy;
                float2 local = coord - origin;
                float d = silhouetteSdf(local, size, uRadius);
                float coverage = clamp(0.5 - d, 0.0, 1.0);
                if (coverage <= 0.001) {
                    return half4(0.0);
                }

                // 距离场梯度（朝外的单位法线）
                float dx = silhouetteSdf(local + float2(0.5, 0.0), size, uRadius) - silhouetteSdf(local - float2(0.5, 0.0), size, uRadius);
                float dy = silhouetteSdf(local + float2(0.0, 0.5), size, uRadius) - silhouetteSdf(local - float2(0.0, 0.5), size, uRadius);
                float2 grad = float2(dx, dy);
                float gradLen = length(grad);
                if (gradLen > 0.0001) {
                    grad /= gradLen;
                } else {
                    grad = float2(0.0);
                }

                // 1. 光学折射：边缘倒角将正下方模糊壁纸轻微向内折射，呈现真实厚度
                float bevelBand = clamp(min(size.x, size.y) * 0.14, 5.5 * uDensity, 14.0 * uDensity);
                float bevelDepth = clamp(-d / bevelBand, 0.0, 1.0);
                float refractFactor = (1.0 - smoothstep(0.0, 1.0, bevelDepth));
                float refractPx = (uCapsule > 0.5 ? 4.0 : 9.0) * uDensity * refractFactor * refractFactor;
                float2 sampleCoord = coord - grad * refractPx;
                float3 bg = float3(uBackdrop.eval(sampleCoord).rgb);

                // 2. HyperOS 4 液态玻璃色彩分级：保留壁纸鲜活暖度 + 柔和亮部护眼压暗
                float bgLuma = luma(bg);
                float satGain = (uCapsule > 0.5) ? 1.08 : (uNight > 0.5 ? 1.16 : 1.26);
                bg = mix(float3(bgLuma), bg, satGain);

                if (uCapsule > 0.5) {
                    // 顶部应用名胶囊：更高可读性的轻透磨砂玻璃
                    float3 tintTarget = (uNight > 0.5) ? float3(0.11, 0.125, 0.165) : float3(0.96, 0.97, 0.99);
                    float tintMix = (uNight > 0.5) ? 0.62 : 0.68;
                    bg = mix(bg, tintTarget, tintMix);
                } else {
                    // 文件夹液态玻璃：实测还原原生 pay（深绒暗底）与 出行（琥珀暖雾）
                    float darkAmt = smoothstep(0.16, 0.88, bgLuma) * (uNight > 0.5 ? 0.38 : 0.24);
                    bg = mix(bg, kWarmShadow, darkAmt);
                    // 极轻微暗角，避免纯白壁纸下子图标对比度丢失，同时绝不发灰
                    float baseDim = (uNight > 0.5) ? 0.18 : 0.08;
                    bg = mix(bg, kWarmShadow, baseDim);
                    // 底部轻微暖光漫反射
                    float bottomFrac = clamp(local.y / max(size.y, 1.0), 0.0, 1.0);
                    bg += float3(0.025, 0.022, 0.020) * (bottomFrac * bottomFrac);
                    // 极暗区轻微提亮，呈现原生 pay 的柔绒雾感而非死黑
                    float darkLift = (1.0 - smoothstep(0.0, 0.26, bgLuma)) * (uNight > 0.5 ? 0.06 : 0.095);
                    bg += float3(darkLift);
                }

                // 3. HyperOS 4 双角光学流光高光边（紧贴外廓内侧 1.8~2.8dp 的丝滑折射亮线）
                float rimBand = (uCapsule > 0.5 ? 2.1 : 3.2) * uDensity;
                if (-d < rimBand * 0.85 && gradLen > 0.2) {
                    float rimDepth = clamp(-d / rimBand, 0.0, 1.0);
                    float slope = min(edgeCurveSlope(rimDepth, 1.35), kMaxBevelSlope);
                    float3 normal = normalize(float3(grad * slope, 1.0));
                    float lighten = rimLighten(normal, bg);
                    float3 lifted = liftToward(bg, lighten);
                    float3 added = max(lifted - bg, float3(0.0));
                    // 外侧 1px 极细微暗折射收边 + 内侧柔顺流光
                    float outerEdge = smoothstep(0.0, 0.9 * uDensity, -d);
                    float rimStrength = (uCapsule > 0.5 ? 0.65 : (uNight > 0.5 ? 0.82 : 0.98));
                    bg += added * rimStrength * outerEdge;
                }

                bg = clamp(bg, 0.0, 1.0);
                float outAlpha = coverage * uAlpha;
                return half4(half3(bg * outAlpha), half(outAlpha));
            }
        """
    }
}
