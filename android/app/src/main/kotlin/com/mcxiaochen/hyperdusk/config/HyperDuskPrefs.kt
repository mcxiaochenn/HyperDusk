package com.mcxiaochen.hyperdusk.config

import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.api.XposedModule

/**
 * 被注入进程内的 RemotePreferences 只读桥。
 *
 * 模块 App 通过 `XposedService.getRemotePreferences` 写入配置后，框架将变更同步至被注入进程。
 * 在 `onModuleLoaded` 阶段调用一次 [attach] 缓存句柄；各 Hook 在运行时读取开关以实现热生效。
 */
internal object HyperDuskPrefs {

    @Volatile
    private var prefs: SharedPreferences? = null

    /** 在模块加载阶段调用一次；同一进程重复调用直接跳过。 */
    fun attach(module: XposedModule) {
        if (prefs != null) return
        prefs = try {
            module.getRemotePreferences(HyperDuskKeys.PREFS_GROUP)
        } catch (t: Throwable) {
            module.log(Log.WARN, HyperDuskKeys.TAG, "remote preferences unavailable, fall back to defaults", t)
            null
        }
    }

    fun getBoolean(key: String, defaultValue: Boolean): Boolean = try {
        prefs?.getBoolean(key, defaultValue) ?: defaultValue
    } catch (_: Throwable) {
        defaultValue
    }

    fun getString(key: String, defaultValue: String?): String? = try {
        prefs?.getString(key, defaultValue) ?: defaultValue
    } catch (_: Throwable) {
        defaultValue
    }

    /** 总开关状态，默认启用；框架不支持 remote 能力时降级为开启。 */
    fun isModuleEnabled(): Boolean = getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true)

    /** 判定子功能是否激活：必须总开关与子开关同时为 true。 */
    fun isFeatureEnabled(featureKey: String): Boolean =
        isModuleEnabled() && getBoolean(featureKey, true)
}
