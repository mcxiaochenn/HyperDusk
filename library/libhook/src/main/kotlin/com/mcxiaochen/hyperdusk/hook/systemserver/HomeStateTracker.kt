package com.mcxiaochen.hyperdusk.hook.systemserver

import android.os.SystemClock
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * `system_server` 侧桌面实时状态跟踪器（Phase 2 Layer 1）。
 *
 * 通过只读旁路监听 `WallpaperController#setWindowWallpaperPosition` 与 `setWallpaperZoomOut`，
 * 仅过滤 `com.miui.home` 窗口，在跨 HyperOS 版本零失效的前提下实时计算：
 *  - 当前桌面页序号（`currentScreenIndex`）与总页数（`screenCount`）；
 *  - 壁纸缩放度（`wallpaperZoom`，用于辅助识别进入编辑/抽屉/过渡态）。
 */
internal object HomeStateTracker {

    private const val TAG = HyperDuskKeys.TAG
    private const val CLASS_WALLPAPER_CONTROLLER = "com.android.server.wm.WallpaperController"
    private const val CLASS_WINDOW_STATE = "com.android.server.wm.WindowState"

    private const val HOOK_WALLPAPER_POS = "system_server:WallpaperController#setWindowWallpaperPosition"
    private const val HOOK_WALLPAPER_ZOOM = "system_server:WallpaperController#setWallpaperZoomOut"

    private val lastLoggedScreen = AtomicInteger(-1)

    @Volatile
    private var lastLoggedZoom: Float = -1f

    @Volatile
    private var owningPackageMethod: Method? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val controllerClass = classLoader.findClassOrNull(CLASS_WALLPAPER_CONTROLLER)
        val windowStateClass = classLoader.findClassOrNull(CLASS_WINDOW_STATE)
        if (controllerClass == null || windowStateClass == null) {
            module.log(
                Log.WARN,
                TAG,
                "home state tracker skipped: WallpaperController or WindowState not found",
            )
            return
        }

        owningPackageMethod = windowStateClass.findMethodOrNull("getOwningPackage")
        installWallpaperPositionHook(module, controllerClass, windowStateClass)
        installWallpaperZoomHook(module, controllerClass, windowStateClass)
    }

    private fun installWallpaperPositionHook(
        module: XposedModule,
        controllerClass: Class<*>,
        windowStateClass: Class<*>,
    ) {
        val method = controllerClass.findMethodOrNull(
            "setWindowWallpaperPosition",
            arrayOf(
                windowStateClass,
                Float::class.javaPrimitiveType!!,
                Float::class.javaPrimitiveType!!,
                Float::class.javaPrimitiveType!!,
                Float::class.javaPrimitiveType!!,
            ),
        )
        if (method == null) {
            module.log(Log.WARN, TAG, "$HOOK_WALLPAPER_POS skipped: method not found")
            return
        }

        module.hookMethod(HOOK_WALLPAPER_POS, method) { chain ->
            val result = chain.proceed()
            if (isIconPullDownEnabled()) {
                val window = chain.getArg(0)
                if (isHomeWindow(window)) {
                    val x = (chain.getArg(1) as? Float) ?: 0f
                    val xStep = (chain.getArg(3) as? Float) ?: 0f
                    handleWallpaperPosition(module, x, xStep)
                }
            }
            result
        }
    }

    private fun installWallpaperZoomHook(
        module: XposedModule,
        controllerClass: Class<*>,
        windowStateClass: Class<*>,
    ) {
        val method = controllerClass.findMethodOrNull(
            "setWallpaperZoomOut",
            arrayOf(
                windowStateClass,
                Float::class.javaPrimitiveType!!,
            ),
        )
        if (method == null) {
            module.log(Log.WARN, TAG, "$HOOK_WALLPAPER_ZOOM skipped: method not found")
            return
        }

        module.hookMethod(HOOK_WALLPAPER_ZOOM, method) { chain ->
            val result = chain.proceed()
            if (isIconPullDownEnabled()) {
                val window = chain.getArg(0)
                if (isHomeWindow(window)) {
                    val zoom = (chain.getArg(1) as? Float) ?: 0f
                    handleWallpaperZoom(module, zoom)
                }
            }
            result
        }
    }

    private fun handleWallpaperPosition(module: XposedModule, x: Float, xStep: Float) {
        if (xStep <= 0f || xStep > 1f || !x.isFinite() || !xStep.isFinite()) return
        val screenCount = (1f / xStep).roundToInt() + 1
        if (screenCount <= 0 || screenCount > 32) return
        val screenIndex = (x / xStep).roundToInt().coerceIn(0, screenCount - 1)
        val state = HomeStateStore.updateWallpaperPosition(
            screenIndex = screenIndex,
            screenCount = screenCount,
            nowMs = SystemClock.uptimeMillis(),
        )
        val prev = lastLoggedScreen.getAndSet(state.currentScreenIndex)
        if (prev != state.currentScreenIndex) {
            module.log(
                Log.INFO,
                TAG,
                "home state: screen=${state.currentScreenIndex + 1}/${state.screenCount} (x=$x, xStep=$xStep)",
            )
        }
    }

    private fun handleWallpaperZoom(module: XposedModule, zoom: Float) {
        if (!zoom.isFinite()) return
        val clamped = zoom.coerceIn(0f, 1f)
        HomeStateStore.updateWallpaperZoom(clamped, SystemClock.uptimeMillis())
        if (clamped >= 0.45f) {
            HomeBridgeService.onLauncherLeftForeground("wallpaper_zoom_out")
        }
        val prev = lastLoggedZoom
        if (prev < 0f || abs(clamped - prev) >= 0.25f || (clamped == 0f && prev > 0f)) {
            lastLoggedZoom = clamped
            module.log(Log.INFO, TAG, "home state: wallpaperZoom=$clamped")
        }
    }

    private fun isHomeWindow(window: Any?): Boolean {
        if (window == null) return false
        val method = owningPackageMethod ?: return false
        return try {
            HyperDuskKeys.PKG_HOME == method.invoke(window)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isIconPullDownEnabled(): Boolean = try {
        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_ICON_PULLDOWN)
    } catch (_: Throwable) {
        false
    }
}
