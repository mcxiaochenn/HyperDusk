package com.mcxiaochen.hyperdusk

import android.app.Application
import android.content.SharedPreferences
import android.provider.Settings
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.atomic.AtomicReference

/**
 * 模块 App 进程 Application：维护与 libxposed 框架服务的连接，
 * 为 Flutter 桥接层提供模块状态读取、总开关与子功能开关写入能力。
 */
class HyperDuskApplication : Application(), XposedServiceHelper.OnServiceListener {
    private val service = AtomicReference<XposedService?>(null)

    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(boundService: XposedService) {
        service.set(boundService)
    }

    override fun onServiceDied(deadService: XposedService) {
        service.compareAndSet(deadService, null)
    }

    fun xposedStatus(): Map<String, Any?> {
        val activeService = service.get()
            ?: return mapOf(
                "connected" to false,
                "message" to "未连接到兼容的 Xposed 框架。",
            )

        return try {
            mapOf(
                "connected" to true,
                "message" to "框架服务已连接。",
                "frameworkName" to activeService.frameworkName,
                "frameworkVersion" to activeService.frameworkVersion,
                "apiVersion" to activeService.apiVersion,
            )
        } catch (error: RuntimeException) {
            mapOf(
                "connected" to false,
                "message" to (error.message ?: "读取框架状态失败。"),
            )
        }
    }

    /**
     * 读取模块完整运行状态。
     *
     * RemotePreferences 与 Settings.System 分别兜底读取：即使框架未连接，
     * 依然保留系统手势设置值展示，避免页面信息丢失。
     */
    fun moduleState(): Map<String, Any?> {
        val prefs = remotePreferences()
        val features = HyperDuskKeys.FEATURE_KEYS.associateWith { key ->
            readBoolean(prefs, key, true)
        }
        return mapOf<String, Any?>(
            "available" to (prefs != null),
            "enabled" to readBoolean(prefs, HyperDuskKeys.PREF_MODULE_ENABLED, true),
            "features" to features,
            "doubleClickVolumeUp" to readSystemSetting(HyperDuskKeys.SETTING_VOLUME_UP_DOUBLE_CLICK),
            "backDoubleTap" to readSystemSetting(HyperDuskKeys.SETTING_BACK_DOUBLE_TAP),
            "backTripleTap" to readSystemSetting(HyperDuskKeys.SETTING_BACK_TRIPLE_TAP),
            "scopes" to HyperDuskKeys.MODULE_SCOPES,
        )
    }

    fun setModuleEnabled(enabled: Boolean): Boolean =
        writeBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, enabled)

    fun setFeatureEnabled(key: String, enabled: Boolean): Boolean {
        if (key !in HyperDuskKeys.FEATURE_KEYS) {
            Log.w(HyperDuskKeys.TAG, "rejected unknown feature key: $key")
            return false
        }
        return writeBoolean(key, enabled)
    }

    /** 使用同步 `commit()` 写入 RemotePreferences，确保返回真实的 Binder 持久化结果。 */
    private fun writeBoolean(key: String, value: Boolean): Boolean {
        val prefs = remotePreferences() ?: return false
        return try {
            prefs.edit().putBoolean(key, value).commit()
        } catch (t: Throwable) {
            Log.w(HyperDuskKeys.TAG, "write $key=$value failed", t)
            false
        }
    }

    private fun remotePreferences(): SharedPreferences? {
        val activeService = service.get() ?: return null
        return try {
            activeService.getRemotePreferences(HyperDuskKeys.PREFS_GROUP)
        } catch (t: Throwable) {
            Log.w(HyperDuskKeys.TAG, "getRemotePreferences(${HyperDuskKeys.PREFS_GROUP}) failed", t)
            null
        }
    }

    private fun readBoolean(
        prefs: SharedPreferences?,
        key: String,
        defaultValue: Boolean,
    ): Boolean = try {
        prefs?.getBoolean(key, defaultValue) ?: defaultValue
    } catch (_: Throwable) {
        defaultValue
    }

    private fun readSystemSetting(key: String): String? = try {
        Settings.System.getString(contentResolver, key)
    } catch (_: Throwable) {
        null
    }
}
