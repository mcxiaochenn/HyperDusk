package com.mcxiaochen.hyperdusk.hook.systemui

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedModule
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `com.android.systemui` 进程 Hook 入口。
 *
 * 在 `Application#onCreate` 之后向主线程投递初始化任务：
 *  1. 预热 [LauncherLayoutRepository]（后台读取 `LauncherProvider` 与图标缓存）；
 *  2. 创建 [IconPullDownOverlayManager]（120fps 同进程收敛浮层）；
 *  3. 启动 [IconPullDownInputController] 并绑定 `overlaySink`。
 */
internal object SystemUiHooks {

    private const val TAG = HyperDuskKeys.TAG
    private const val CLASS_APPLICATION = "android.app.Application"

    @Volatile
    var layoutRepository: LauncherLayoutRepository? = null
        private set

    @Volatile
    var overlayManager: IconPullDownOverlayManager? = null
        private set

    @Volatile
    var inputController: IconPullDownInputController? = null
        private set

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val target = classLoader.findClassOrNull(CLASS_APPLICATION)?.findMethodOrNull("onCreate")
        if (target == null) {
            module.log(
                Log.WARN,
                TAG,
                "systemui hooks skipped: $CLASS_APPLICATION#onCreate not found",
            )
            return
        }

        val installed = AtomicBoolean(false)
        IconPullDownShadeGuard.install(module, classLoader)
        module.hookMethod("systemui:$CLASS_APPLICATION#onCreate", target) { chain ->
            val result = chain.proceed()
            val app = chain.getThisObject() as? Application
            if (app != null && installed.compareAndSet(false, true)) {
                module.log(Log.INFO, TAG, "systemui injected, scheduling icon pull-down stack")
                Handler(Looper.getMainLooper()).post {
                    try {
                        val repo = LauncherLayoutRepository(module, app)
                        repo.startAndWarmup()
                        val wallpaperBlur = WallpaperBlurEngine(module, app)
                        wallpaperBlur.startAndWarmup()
                        val bridge = SystemServerHomeBridge(module)
                        val ping = bridge.ping()
                        val manager = IconPullDownOverlayManager(module, app, repo, bridge, wallpaperBlur)
                        val controller = IconPullDownInputController(module, app, classLoader)
                        controller.overlaySink = manager
                        if (controller.start()) {
                            layoutRepository = repo
                            overlayManager = manager
                            inputController = controller
                            module.log(
                                Log.INFO,
                                TAG,
                                "systemui icon pull-down ready (repo=${layoutRepository != null}, " +
                                    "overlay=${overlayManager != null}, input=${inputController != null}, " +
                                    "homeBridgeAlive=${ping.alive}, bridgeVer=${ping.version}, a11yReady=${ping.accessibilityReady})",
                            )
                        }
                    } catch (t: Throwable) {
                        module.log(Log.ERROR, TAG, "systemui icon pull-down init failed", t)
                    }
                }
            }
            result
        }
    }
}
