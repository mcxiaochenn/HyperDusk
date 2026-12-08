package com.mcxiaochen.hyperdusk

import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.AppProcessHooks
import com.mcxiaochen.hyperdusk.hook.systemserver.SystemServerHooks
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

/**
 * libxposed API 102 模块入口（全限定名须与 `META-INF/xposed/java_init.list` 保持一致）。
 *
 * 负责进程白名单过滤、RemotePreferences 初始化与各作用域 Hook 安装分发。
 */
class HyperDuskModule : XposedModule() {

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        if (!isTargetProcess(param)) {
            log(Log.INFO, TAG, "loaded in ${param.processName}, not a target process, detached")
            detach()
            return
        }
        log(
            Log.INFO,
            TAG,
            "loaded in ${param.processName} (systemServer=${param.isSystemServer}), " +
                "framework=$frameworkName($frameworkVersionCode) api=$apiVersion",
        )
        HyperDuskPrefs.attach(this)
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        installSafely(HyperDuskKeys.PROCESS_SYSTEM_SERVER) {
            SystemServerHooks.install(this, param.classLoader)
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage) return

        when (param.packageName) {
            HyperDuskKeys.PKG_SETTINGS -> installSafely(HyperDuskKeys.PKG_SETTINGS) {
                AppProcessHooks.installSettings(this, param.classLoader)
            }

            HyperDuskKeys.PKG_SYSTEMUI -> installSafely(HyperDuskKeys.PKG_SYSTEMUI) {
                AppProcessHooks.installSystemUi(this, param.classLoader)
            }

            HyperDuskKeys.PKG_SECURITYCORE -> installSafely(HyperDuskKeys.PKG_SECURITYCORE) {
                AppProcessHooks.installSecurityCore(this, param.classLoader)
            }

            HyperDuskKeys.PKG_THEMEMANAGER -> installSafely(HyperDuskKeys.PKG_THEMEMANAGER) {
                AppProcessHooks.installThemeManager(this, param.classLoader)
            }

            HyperDuskKeys.PKG_XIAOMI_BLUETOOTH -> installSafely(HyperDuskKeys.PKG_XIAOMI_BLUETOOTH) {
                AppProcessHooks.installXiaomiBluetooth(this, param.classLoader)
            }

            HyperDuskKeys.PKG_MILINK_SERVICE -> installSafely(HyperDuskKeys.PKG_MILINK_SERVICE) {
                AppProcessHooks.installMiLinkService(this, param.classLoader)
            }
        }
    }

    private fun isTargetProcess(param: ModuleLoadedParam): Boolean =
        param.isSystemServer ||
            param.processName == HyperDuskKeys.PKG_SETTINGS ||
            param.processName == HyperDuskKeys.PKG_SYSTEMUI ||
            param.processName == HyperDuskKeys.PKG_SECURITYCORE ||
            param.processName == HyperDuskKeys.PKG_THEMEMANAGER ||
            param.processName == HyperDuskKeys.PKG_XIAOMI_BLUETOOTH ||
            param.processName.startsWith("${HyperDuskKeys.PKG_XIAOMI_BLUETOOTH}:") ||
            param.processName == HyperDuskKeys.PKG_MILINK_SERVICE ||
            param.processName.startsWith("${HyperDuskKeys.PKG_MILINK_SERVICE}:")

    private inline fun installSafely(tag: String, block: () -> Unit) {
        try {
            block()
            log(Log.INFO, TAG, "hooks installed: $tag")
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "hooks install failed: $tag", t)
        }
    }

    private companion object {
        const val TAG = HyperDuskKeys.TAG
    }
}
