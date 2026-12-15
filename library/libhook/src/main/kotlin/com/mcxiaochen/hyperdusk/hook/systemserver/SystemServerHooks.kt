package com.mcxiaochen.hyperdusk.hook.systemserver

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findFieldOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import com.mcxiaochen.hyperdusk.hook.core.tryDeoptimize
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `system_server` 进程 Hook 安装器。
 *
 * 当前承载两项系统级执行能力：
 *  1. 背部轻敲 → 手电筒：拦截配置清除逻辑以保留 `turn_on_torch`，并在触发时修正广播参数；
 *  2. 双击音量上键：通过 [VolumeUpDoubleClickHook] 旁路监听按键并分发配置动作。
 *
 * 所有业务开关均在手势触发期读取 RemotePreferences，使模块总开关与子功能开关支持热切换，
 * 无需重启 `system_server`。
 */
internal object SystemServerHooks {

    private const val TAG = HyperDuskKeys.TAG

    private const val CLASS_BACK_TAP = "com.miui.server.input.MiuiBackTapGestureService"
    private const val CLASS_SHORT_CUT_ACTIONS = "com.miui.server.input.util.ShortCutActionsUtils"
    private const val FUNCTION_TURN_ON_TORCH = "turn_on_torch"
    private const val ACTION_BACK_DOUBLE_TAP = HyperDuskKeys.SETTING_BACK_DOUBLE_TAP
    private const val ACTION_BACK_TRIPLE_TAP = HyperDuskKeys.SETTING_BACK_TRIPLE_TAP

    private const val ACTION_TOGGLE_TORCH = "miui.intent.action.TOGGLE_TORCH"
    private const val EXTRA_IS_TOGGLE = "miui.intent.extra.IS_TOGGLE"

    private const val HOOK_BACK_TAP_UNSUPPORTED = "system_server:MiuiBackTapGestureService#removeUnsupportedFunction"
    private const val HOOK_TRIGGER_FUNCTION = "system_server:ShortCutActionsUtils#triggerFunction"

    private val loggedTorchToggleFix = AtomicBoolean(false)
    private val loggedDisabledSkip = AtomicBoolean(false)
    private val loggedSwitchReadFailure = AtomicBoolean(false)

    fun install(module: XposedModule, classLoader: ClassLoader) {
        module.log(
            Log.INFO,
            TAG,
            "installing system_server hooks (switches are evaluated dynamically at gesture time)",
        )
        installBackTapTorchHook(module, classLoader)
        installBackTapTorchToggleHook(module, classLoader)
        VolumeUpDoubleClickHook.install(module, classLoader)
        HomeStateTracker.install(module, classLoader)
        HomeBridgeService.install(module, classLoader)
    }

    private fun isBackTapTorchEnabled(module: XposedModule): Boolean = try {
        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_BACK_TAP_TORCH)
    } catch (t: Throwable) {
        if (loggedSwitchReadFailure.compareAndSet(false, true)) {
            module.log(
                Log.WARN,
                TAG,
                "read ${HyperDuskKeys.FEATURE_BACK_TAP_TORCH} failed, treat as enabled",
                t,
            )
        }
        true
    }

    /**
     * 修正背部轻敲触发手电筒时的开关逻辑：
     * 原生 `ShortCutActionsUtils#launchTorch(Bundle)` 在 bundle 非空且缺少 `extra_torch_enabled`
     * 时默认只关闭不开启；背部轻敲传入的 bundle 仅含事件上报字段，因此直接发送带
     * `IS_TOGGLE=true` 的翻转广播，并跳过原 `launchTorch` 分支。
     */
    private fun installBackTapTorchToggleHook(module: XposedModule, classLoader: ClassLoader) {
        val method = classLoader.findClassOrNull(CLASS_SHORT_CUT_ACTIONS)?.findMethodOrNull(
            "triggerFunction",
            arrayOf(
                String::class.java,
                String::class.java,
                Bundle::class.java,
                Boolean::class.javaPrimitiveType!!,
            ),
        )
        if (method == null) {
            module.log(
                Log.WARN,
                TAG,
                "back tap torch toggle fix skipped: $CLASS_SHORT_CUT_ACTIONS#triggerFunction(String,String,Bundle,boolean) not found",
            )
            return
        }
        module.hookMethod(HOOK_TRIGGER_FUNCTION, method) { chain ->
            val function = chain.getArg(0) as? String
            val action = chain.getArg(1) as? String
            val isBackTapTorch = function == FUNCTION_TURN_ON_TORCH &&
                (action == ACTION_BACK_DOUBLE_TAP || action == ACTION_BACK_TRIPLE_TAP)
            if (!isBackTapTorch) {
                chain.proceed()
            } else if (!isBackTapTorchEnabled(module)) {
                if (loggedDisabledSkip.compareAndSet(false, true)) {
                    module.log(
                        Log.INFO,
                        TAG,
                        "back tap torch paused by preference switch (action=$action), trigger suppressed",
                    )
                }
                // 关闭状态时不执行手电筒触发（也不透传给默认恒关灯的 launchTorch，避免误关手电筒）
                false
            } else {
                try {
                    val sent = sendTorchToggleBroadcast(chain.getThisObject())
                    if (sent) {
                        if (loggedTorchToggleFix.compareAndSet(false, true)) {
                            module.log(
                                Log.INFO,
                                TAG,
                                "back tap torch: sent TOGGLE_TORCH(IS_TOGGLE=true) directly (action=$action)",
                            )
                        }
                        true
                    } else {
                        module.log(Log.WARN, TAG, "back tap torch: sendBroadcast failed, fall back to original")
                        chain.proceed()
                    }
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "back tap torch toggle redirect failed, fall back to original", t)
                    chain.proceed()
                }
            }
        }
    }

    private fun sendTorchToggleBroadcast(shortCutActionsInstance: Any?): Boolean {
        val context = ScReflect.fieldValue(shortCutActionsInstance, "mContext") as? Context ?: return false
        val intent = Intent(ACTION_TOGGLE_TORCH).apply {
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra(EXTRA_IS_TOGGLE, true)
        }
        context.sendBroadcast(intent)
        return true
    }

    /**
     * 拦截 `MiuiBackTapGestureService#removeUnsupportedFunction()`，防止系统在开机初始化或
     * 切换用户时将 `turn_on_torch` 强行覆写回 `none`。
     */
    private fun installBackTapTorchHook(module: XposedModule, classLoader: ClassLoader) {
        val clazz = classLoader.findClassOrNull(CLASS_BACK_TAP)
        if (clazz == null) {
            module.log(Log.WARN, TAG, "back tap hook skipped, class not found: $CLASS_BACK_TAP")
            return
        }
        val target = clazz.findMethodOrNull("removeUnsupportedFunction")
        if (target == null) {
            module.log(Log.WARN, TAG, "back tap hook skipped, method not found: $CLASS_BACK_TAP#removeUnsupportedFunction")
            return
        }

        module.tryDeoptimize(clazz.findMethodOrNull("backTapSettingsInit"), "caller of removeUnsupportedFunction")
        module.tryDeoptimize(clazz.findMethodOrNull("updateSettings"), "caller of removeUnsupportedFunction")

        val doubleTapField = clazz.findFieldOrNull("mBackDoubleTapFunction")
        val tripleTapField = clazz.findFieldOrNull("mBackTripleTapFunction")
        if (doubleTapField == null && tripleTapField == null) {
            module.log(
                Log.WARN,
                TAG,
                "back tap hook: function fields not found, removeUnsupportedFunction will be fully suppressed",
            )
        }
        val loggedKeepTorch = AtomicBoolean(false)

        module.hookMethod(HOOK_BACK_TAP_UNSUPPORTED, target) { chain ->
            val service = chain.getThisObject()
            val doubleTap = doubleTapField.readStringOrNull(service)
            val tripleTap = tripleTapField.readStringOrNull(service)
            val cannotInspect = doubleTapField == null && tripleTapField == null
            val keepTorch = cannotInspect ||
                doubleTap == FUNCTION_TURN_ON_TORCH ||
                tripleTap == FUNCTION_TURN_ON_TORCH

            if (keepTorch) {
                if (loggedKeepTorch.compareAndSet(false, true)) {
                    module.log(
                        Log.INFO,
                        TAG,
                        "back tap: keep turn_on_torch (back_double_tap=$doubleTap, back_triple_tap=$tripleTap)",
                    )
                }
                null
            } else {
                chain.proceed()
            }
        }
    }

    private fun Field?.readStringOrNull(target: Any?): String? {
        val field = this ?: return null
        if (target == null) return null
        return try {
            field.get(target) as? String
        } catch (_: Throwable) {
            null
        }
    }
}
