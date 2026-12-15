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
 * 在 `Application#onCreate` 之后向主线程投递初始化任务，挂载 [IconPullDownInputController]。
 */
internal object SystemUiHooks {

    private const val TAG = HyperDuskKeys.TAG
    private const val CLASS_APPLICATION = "android.app.Application"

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
        module.hookMethod("systemui:$CLASS_APPLICATION#onCreate", target) { chain ->
            val result = chain.proceed()
            val app = chain.getThisObject() as? Application
            if (app != null && installed.compareAndSet(false, true)) {
                module.log(Log.INFO, TAG, "systemui injected, scheduling icon pull-down input monitor")
                Handler(Looper.getMainLooper()).post {
                    try {
                        val controller = IconPullDownInputController(module, app, classLoader)
                        if (controller.start()) {
                            inputController = controller
                            module.log(
                                Log.INFO,
                                TAG,
                                "systemui icon pull-down retained (active=${inputController != null})",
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
