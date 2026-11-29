package com.mcxiaochen.hyperdusk

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.platform.RootShell
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

/**
 * Flutter ⇄ Android 原生桥接 Activity。
 *
 * 所有通道方法仅返回基础可序列化类型，任何异常均在原生侧收敛为降级值，不直接抛向 Dart。
 */
class MainActivity : FlutterActivity() {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            HyperDuskKeys.CHANNEL_NAME,
        ).setMethodCallHandler { call, result ->
            val app = application as HyperDuskApplication
            try {
                when (call.method) {
                    "getXposedStatus" -> result.success(app.xposedStatus())
                    "getModuleState" -> result.success(app.moduleState())
                    "setModuleEnabled" -> result.success(
                        call.argument<Boolean>("enabled")?.let(app::setModuleEnabled) ?: false,
                    )
                    "setFeatureEnabled" -> {
                        val key = call.argument<String>("key")
                        val enabled = call.argument<Boolean>("enabled")
                        result.success(
                            if (key != null && enabled != null) {
                                app.setFeatureEnabled(key, enabled)
                            } else {
                                false
                            },
                        )
                    }
                    "restartScopes" -> {
                        val rawScopes = call.argument<List<*>>("scopes")
                            ?.filterIsInstance<String>()
                            .orEmpty()
                        handleRestartScopes(rawScopes, result)
                    }
                    "openSettings" -> result.success(openSettings(call.argument<String>("target")))
                    "openUrl" -> result.success(openUrl(call.argument<String>("url")))
                    else -> result.notImplemented()
                }
            } catch (t: Throwable) {
                Log.e(HyperDuskKeys.TAG, "method ${call.method} failed", t)
                result.success(fallbackResult(call.method))
            }
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun handleRestartScopes(scopes: List<String>, result: MethodChannel.Result) {
        ioExecutor.execute {
            val payload = try {
                RootShell.restartScopes(scopes)
            } catch (t: Throwable) {
                Log.e(HyperDuskKeys.TAG, "restartScopes failed", t)
                mapOf(
                    "ok" to false,
                    "noRoot" to false,
                    "succeeded" to emptyList<String>(),
                    "failed" to scopes,
                    "message" to "重启作用域失败：${t.message ?: "未知错误"}",
                )
            }
            mainHandler.post { result.success(payload) }
        }
    }

    private fun fallbackResult(method: String): Any? = when (method) {
        "setModuleEnabled", "setFeatureEnabled", "openSettings", "openUrl" -> false
        "restartScopes" -> mapOf(
            "ok" to false,
            "noRoot" to false,
            "succeeded" to emptyList<String>(),
            "failed" to emptyList<String>(),
            "message" to "执行重启作用域失败。",
        )
        else -> null
    }

    private fun openSettings(target: String?): Boolean = when (target) {
        "shortcut" -> launch(securityCoreIntent(SHORTCUT_ACTIVITY)) || launch(accessibilityIntent())
        "backtap" -> launch(securityCoreIntent(BACKTAP_ACTIVITY)) || launch(accessibilityIntent())
        "accessibility" -> launch(accessibilityIntent())
        "thememanager" -> launchThemeManager()
        else -> false
    }

    private fun launchThemeManager(): Boolean {
        val launchIntent = packageManager.getLaunchIntentForPackage(HyperDuskKeys.PKG_THEMEMANAGER)
        if (launchIntent != null && launch(launchIntent)) return true
        return launch(
            Intent().setComponent(
                ComponentName(HyperDuskKeys.PKG_THEMEMANAGER, THEMEMANAGER_MAIN_ACTIVITY),
            ),
        )
    }

    private fun openUrl(url: String?): Boolean {
        val target = url?.trim().orEmpty()
        if (target.isEmpty()) return false
        return launch(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
    }

    private fun securityCoreIntent(activityName: String): Intent =
        Intent().setComponent(ComponentName(HyperDuskKeys.PKG_SECURITYCORE, activityName))

    private fun accessibilityIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    private fun launch(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (t: Throwable) {
        Log.w(HyperDuskKeys.TAG, "startActivity failed: $intent", t)
        false
    }

    private companion object {
        const val SHORTCUT_ACTIVITY = "com.miui.miinput.gesture.GestureShortcutActivity"
        const val BACKTAP_ACTIVITY = "com.miui.miinput.gesture.backtap.BackTapSettingsActivity"
        const val THEMEMANAGER_MAIN_ACTIVITY = "com.android.thememanager.ThemeResourceTabActivity"
    }
}
