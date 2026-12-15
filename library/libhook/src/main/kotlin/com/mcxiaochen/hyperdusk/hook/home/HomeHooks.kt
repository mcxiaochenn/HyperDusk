package com.mcxiaochen.hyperdusk.hook.home

import android.util.Log
import com.mcxiaochen.hyperdusk.config.HomeRuntimeState
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import io.github.libxposed.api.XposedModule

/**
 * `com.miui.home` 作用域入口（Phase 2 FRB 符号与版本指纹探针）。
 *
 * 启动时检测桌面运行时形态、FRB 导出符号完整性与 `frb_get_rust_content_hash()` 指纹，
 * 并判定运行模式（`PROBE_NATIVE_READY` 或 `PROBE_DEGRADED`），全程只读、不改写内存指令。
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
                "home: native probe load failed (${HomeNativeBridge.lastLoadError}), mode=DEGRADED",
            )
            return
        }

        val abiVersion = HomeNativeBridge.getAbiVersionOrZero()
        val runtimeFlags = HomeNativeBridge.probeHomeRuntimeFlags()
        val frbFlags = HomeNativeBridge.probeFrbSymbolFlags()
        val frbHash = if ((frbFlags and HomeNativeBridge.FRB_FLAG_HASH) != 0) {
            HomeNativeBridge.readFrbContentHash()
        } else {
            0
        }

        val hasAppLauncher = (runtimeFlags and HomeNativeBridge.RUNTIME_FLAG_APP_LAUNCHER) != 0
        val hasFlutterApp = (runtimeFlags and HomeNativeBridge.RUNTIME_FLAG_FLUTTER_APP) != 0
        val hasHyperFlutter = (runtimeFlags and HomeNativeBridge.RUNTIME_FLAG_HYPEROS_FLUTTER) != 0
        val nativeReady = (frbFlags and HomeNativeBridge.FRB_FLAGS_ALL) == HomeNativeBridge.FRB_FLAGS_ALL && frbHash != 0
        val probeMode = if (nativeReady) HomeRuntimeState.PROBE_NATIVE_READY else HomeRuntimeState.PROBE_DEGRADED

        module.log(
            Log.INFO,
            HyperDuskKeys.TAG,
            "home: native probe done (abi=$abiVersion, mode=$probeMode, " +
                "appLauncher=$hasAppLauncher, flutterApp=$hasFlutterApp, hyperOsFlutter=$hasHyperFlutter, " +
                "frbMask=0x${frbFlags.toString(16)}, frbHash=$frbHash)",
        )
    }
}
