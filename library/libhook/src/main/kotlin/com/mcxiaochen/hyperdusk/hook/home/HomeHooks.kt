package com.mcxiaochen.hyperdusk.hook.home

import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import io.github.libxposed.api.XposedModule

/**
 * `com.miui.home` 作用域入口（Phase 1 工程底座）。
 *
 * 当前阶段不修改桌面任何行为，仅在功能开启或调试探测时记录运行时形态与 Native 探针就绪状态；
 * Phase 2 将在此处挂接 FRB 实时状态旁路与跨进程状态同步。
 */
internal object HomeHooks {

    fun install(module: XposedModule, @Suppress("UNUSED_PARAMETER") classLoader: ClassLoader) {
        val enabled = HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_ICON_PULLDOWN)
        if (!enabled) {
            module.log(
                Log.INFO,
                HyperDuskKeys.TAG,
                "home: icon_pulldown disabled (default=false), skip native probe",
            )
            return
        }

        val loaded = HomeNativeBridge.ensureLoaded()
        if (!loaded) {
            module.log(
                Log.WARN,
                HyperDuskKeys.TAG,
                "home: native probe load failed (${HomeNativeBridge.lastLoadError}), will use fallback mode",
            )
            return
        }

        val abiVersion = HomeNativeBridge.getAbiVersionOrZero()
        val flags = HomeNativeBridge.probeHomeRuntimeFlags()
        val hasAppLauncher = (flags and HomeNativeBridge.RUNTIME_FLAG_APP_LAUNCHER) != 0
        val hasFlutterApp = (flags and HomeNativeBridge.RUNTIME_FLAG_FLUTTER_APP) != 0
        val hasHyperFlutter = (flags and HomeNativeBridge.RUNTIME_FLAG_HYPEROS_FLUTTER) != 0
        module.log(
            Log.INFO,
            HyperDuskKeys.TAG,
            "home: native probe ready (abi=$abiVersion, appLauncher=$hasAppLauncher, " +
                "flutterApp=$hasFlutterApp, hyperOsFlutter=$hasHyperFlutter)",
        )
    }
}
