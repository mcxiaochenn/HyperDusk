package com.mcxiaochen.hyperdusk.hook.core

import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.headset.MiLinkHeadsetHooks
import com.mcxiaochen.hyperdusk.hook.headset.SettingsHeadsetHooks
import com.mcxiaochen.hyperdusk.hook.headset.XiaomiBluetoothHooks
import com.mcxiaochen.hyperdusk.hook.securitycore.SecurityCoreHooks
import com.mcxiaochen.hyperdusk.hook.thememanager.ThemeManagerHooks
import io.github.libxposed.api.XposedModule
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 普通应用进程 Hook 分发器。
 *
 * - `com.android.settings` / `com.android.systemui`：注入探针，记录进程活跃日志并为后续模块功能预留入口；
 * - `com.miui.securitycore`：快捷手势与背部轻敲 UI 注入；
 * - `com.android.thememanager`：主题商店允许用户从 SD 卡导入并应用自己的主题。
 */
internal object AppProcessHooks {

    private const val CLASS_APPLICATION = "android.app.Application"

    fun installSettings(module: XposedModule, classLoader: ClassLoader) {
        installInjectionSmokeHook(module, classLoader, "settings")
        SettingsHeadsetHooks.install(module, classLoader)
    }

    fun installSystemUi(module: XposedModule, classLoader: ClassLoader) {
        installInjectionSmokeHook(module, classLoader, "systemui")
    }

    fun installSecurityCore(module: XposedModule, classLoader: ClassLoader) {
        SecurityCoreHooks.install(module, classLoader)
    }

    fun installThemeManager(module: XposedModule, classLoader: ClassLoader) {
        ThemeManagerHooks.install(module, classLoader)
    }

    fun installXiaomiBluetooth(module: XposedModule, classLoader: ClassLoader) {
        XiaomiBluetoothHooks.install(module, classLoader)
    }

    fun installMiLinkService(module: XposedModule, classLoader: ClassLoader) {
        MiLinkHeadsetHooks.install(module, classLoader)
    }

    private fun installInjectionSmokeHook(
        module: XposedModule,
        classLoader: ClassLoader,
        processTag: String,
    ) {
        val target = classLoader.findClassOrNull(CLASS_APPLICATION)?.findMethodOrNull("onCreate")
        if (target == null) {
            module.log(
                Log.WARN,
                HyperDuskKeys.TAG,
                "injection smoke hook skipped: $CLASS_APPLICATION#onCreate not found",
            )
            return
        }
        val logged = AtomicBoolean(false)
        module.hookMethod("$processTag:$CLASS_APPLICATION#onCreate", target) { chain ->
            if (logged.compareAndSet(false, true)) {
                module.log(Log.INFO, HyperDuskKeys.TAG, "$processTag injected, module is active in this process")
            }
            chain.proceed()
        }
    }
}
