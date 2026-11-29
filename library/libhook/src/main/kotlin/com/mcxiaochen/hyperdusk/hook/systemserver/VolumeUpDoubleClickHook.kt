package com.mcxiaochen.hyperdusk.hook.systemserver

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.ViewConfiguration
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import com.mcxiaochen.hyperdusk.hook.core.tryDeoptimize
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 双击音量上键（灭屏/AOD 下触发 `Settings.System` 中配置的动作）。
 *
 * 采用双观察点旁路监听：
 *  - 主观察点：`SingleKeyGestureDetector#interceptKey(KeyEvent, boolean, int)`
 *  - 兜底观察点：`BaseMiuiPhoneWindowManager#interceptKeyBeforeQueueingInternal(KeyEvent, int, boolean)`
 *
 * 通过「KeyEvent 实例 + eventTime」对同一次按键去重，不吞掉原始按键事件，保留正常音量调节。
 * 触发条件与原生双击音量下极速相机一致：仅灭屏（含 AOD）触发，媒体播放或通话中不触发。
 */
internal object VolumeUpDoubleClickHook {

    private const val TAG = HyperDuskKeys.TAG
    private const val SETTINGS_KEY = HyperDuskKeys.SETTING_VOLUME_UP_DOUBLE_CLICK

    private const val FUNCTION_LAUNCH_CAMERA = "launch_camera"
    private const val FUNCTION_TURN_ON_TORCH = "turn_on_torch"
    private const val FUNCTION_MI_PAY = "mi_pay"
    private const val FUNCTION_LAUNCH_SMARTHOME = "launch_smarthome"
    private const val FUNCTION_NONE = "none"

    private val ALLOWED_FUNCTIONS = setOf(
        FUNCTION_LAUNCH_CAMERA,
        FUNCTION_TURN_ON_TORCH,
        FUNCTION_MI_PAY,
        FUNCTION_LAUNCH_SMARTHOME,
    )

    private const val ACTION_REASON = "double_click_power_key"

    private const val CLASS_DETECTOR = "com.android.server.policy.SingleKeyGestureDetector"
    private const val CLASS_PHONE_WINDOW_MANAGER = "com.android.server.policy.PhoneWindowManager"
    private const val CLASS_MIUI_PHONE_WINDOW_MANAGER = "com.android.server.policy.BaseMiuiPhoneWindowManager"
    private const val CLASS_SHORT_CUT_ACTIONS = "com.miui.server.input.util.ShortCutActionsUtils"

    private const val HOOK_INTERCEPT_KEY = "system_server:SingleKeyGestureDetector#interceptKey"
    private const val HOOK_MIUI_INTERCEPT_KEY =
        "system_server:BaseMiuiPhoneWindowManager#interceptKeyBeforeQueueingInternal"
    private const val HOOK_GET_SHORT_CUT_ACTIONS = "system_server:ShortCutActionsUtils#getInstance"

    /** WindowManagerPolicy.FLAG_INJECTED */
    private const val FLAG_INJECTED = 0x01000000

    private var multiPressTimeoutMs = 400L

    private val loggedTrackerEvents = AtomicBoolean(false)
    private val loggedMissingContext = AtomicBoolean(false)
    private val loggedTrigger = AtomicBoolean(false)
    private val loggedTriggerFailure = AtomicBoolean(false)
    private val loggedInvalidValue = AtomicBoolean(false)
    private val loggedAudioSkip = AtomicBoolean(false)
    private val loggedDisabled = AtomicBoolean(false)

    @Volatile
    private var mainHandler: Handler? = null

    private var lastVolumeUpDownTime = 0L

    @Volatile
    private var lastSeenEvent: KeyEvent? = null

    @Volatile
    private var lastSeenEventTime = -1L

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val detectorClass = classLoader.findClassOrNull(CLASS_DETECTOR)
        val interceptKey = detectorClass?.findMethodOrNull(
            "interceptKey",
            arrayOf(KeyEvent::class.java, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
        )
        if (interceptKey == null) {
            module.log(Log.WARN, TAG, "primary hook target not found: $CLASS_DETECTOR#interceptKey")
        }

        val phoneWindowManager = classLoader.findClassOrNull(CLASS_PHONE_WINDOW_MANAGER)
        module.tryDeoptimize(
            phoneWindowManager?.findMethodOrNull(
                "handleKeyGesture",
                arrayOf(KeyEvent::class.java, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!),
            ),
            "caller of SingleKeyGestureDetector#interceptKey",
        )
        module.tryDeoptimize(
            phoneWindowManager?.findMethodOrNull(
                "interceptKeyBeforeQueueing",
                arrayOf(KeyEvent::class.java, Int::class.javaPrimitiveType!!),
            ),
            "caller of handleKeyGesture",
        )

        multiPressTimeoutMs = ViewConfiguration.getMultiPressTimeout().toLong()
        mainHandler = Handler(Looper.getMainLooper())

        ShortCutActionsBridge.install(module, classLoader)

        val primaryInstalled = interceptKey != null &&
            installKeyHook(module, HOOK_INTERCEPT_KEY, interceptKey, interactiveArgIndex = 1)
        val fallbackInstalled = installMiuiKeyHook(module, classLoader)

        if (!primaryInstalled && !fallbackInstalled) {
            module.log(Log.ERROR, TAG, "volume up double click disabled: no key hook could be installed")
            return
        }
        module.log(
            Log.INFO,
            TAG,
            "volume up double click hooks installed (primary=$primaryInstalled, " +
                "miuiFallback=$fallbackInstalled, multiPressTimeout=${multiPressTimeoutMs}ms)",
        )
    }

    private fun installKeyHook(
        module: XposedModule,
        hookId: String,
        method: Method,
        interactiveArgIndex: Int,
        policyFlagsArgIndex: Int? = null,
    ): Boolean = module.hookMethod(hookId, method) { chain ->
        try {
            val event = chain.getArg(0)
            val interactive = chain.getArg(interactiveArgIndex) as? Boolean ?: false
            val injected = if (policyFlagsArgIndex != null) {
                val policyFlags = chain.getArg(policyFlagsArgIndex) as? Int ?: 0
                (policyFlags and FLAG_INJECTED) != 0
            } else {
                false
            }
            if (event is KeyEvent && !injected) {
                onKeyEvent(module, event, interactive)
            }
        } catch (t: Throwable) {
            module.log(Log.ERROR, TAG, "volume up double click tracker error", t)
        }
        chain.proceed()
    } != null

    private fun installMiuiKeyHook(module: XposedModule, classLoader: ClassLoader): Boolean {
        val method = classLoader.findClassOrNull(CLASS_MIUI_PHONE_WINDOW_MANAGER)?.findMethodOrNull(
            "interceptKeyBeforeQueueingInternal",
            arrayOf(
                KeyEvent::class.java,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
            ),
        )
        if (method == null) {
            module.log(
                Log.WARN,
                TAG,
                "miui key hook not found: $CLASS_MIUI_PHONE_WINDOW_MANAGER#interceptKeyBeforeQueueingInternal",
            )
            return false
        }
        return installKeyHook(
            module,
            HOOK_MIUI_INTERCEPT_KEY,
            method,
            interactiveArgIndex = 2,
            policyFlagsArgIndex = 1,
        )
    }

    private fun onKeyEvent(module: XposedModule, event: KeyEvent, interactive: Boolean) {
        if (isDuplicateFromSecondaryHook(event)) return
        if (event.action != KeyEvent.ACTION_DOWN) return
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP) {
            lastVolumeUpDownTime = 0L
            return
        }
        if (loggedTrackerEvents.compareAndSet(false, true)) {
            module.log(Log.INFO, TAG, "volume up key observed (interactive=$interactive), double tap detection armed")
        }

        val now = SystemClock.uptimeMillis()
        val previous = lastVolumeUpDownTime
        if (previous != 0L && now - previous in 0..multiPressTimeoutMs) {
            lastVolumeUpDownTime = 0L
            val handler = mainHandler ?: return
            handler.post { dispatch(module, interactive) }
        } else {
            lastVolumeUpDownTime = now
        }
    }

    private fun isDuplicateFromSecondaryHook(event: KeyEvent): Boolean {
        if (lastSeenEvent === event && lastSeenEventTime == event.eventTime) return true
        lastSeenEvent = event
        lastSeenEventTime = event.eventTime
        return false
    }

    private fun dispatch(module: XposedModule, interactiveFallback: Boolean) {
        try {
            if (!HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_VOLUME_UP_DOUBLE_CLICK)) {
                if (loggedDisabled.compareAndSet(false, true)) {
                    module.log(
                        Log.INFO,
                        TAG,
                        "volume up double click paused by preference switch",
                    )
                }
                return
            }

            val context = ShortCutActionsBridge.context
            if (context == null) {
                if (loggedMissingContext.compareAndSet(false, true)) {
                    module.log(
                        Log.WARN,
                        TAG,
                        "volume up double click: system context not captured, action dropped",
                    )
                }
                return
            }

            val function = readConfiguredFunction(module, context) ?: return
            if (!isScreenOff(context, interactiveFallback)) return
            if (isAudioActive(module, context)) return

            wakeUp(module, context, function)
            if (ShortCutActionsBridge.trigger(function)) {
                if (loggedTrigger.compareAndSet(false, true)) {
                    module.log(Log.INFO, TAG, "volume up double click -> $function")
                }
            } else if (loggedTriggerFailure.compareAndSet(false, true)) {
                module.log(Log.WARN, TAG, "volume up double click: ShortCutActionsUtils#triggerFunction unavailable")
            }
        } catch (t: Throwable) {
            module.log(Log.ERROR, TAG, "volume up double click dispatch failed", t)
        }
    }

    private fun readConfiguredFunction(module: XposedModule, context: Context): String? {
        val value = try {
            Settings.System.getString(context.contentResolver, SETTINGS_KEY)
        } catch (_: Throwable) {
            null
        }?.trim()
        if (value.isNullOrEmpty() || value == FUNCTION_NONE) return null
        if (value !in ALLOWED_FUNCTIONS) {
            if (loggedInvalidValue.compareAndSet(false, true)) {
                module.log(Log.WARN, TAG, "volume up double click: unsupported function value \"$value\"")
            }
            return null
        }
        return value
    }

    private fun isScreenOff(context: Context, interactiveFallback: Boolean): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val interactive = powerManager?.isInteractive ?: interactiveFallback
        return !interactive
    }

    private fun isAudioActive(module: XposedModule, context: Context): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null) {
            try {
                val mode = audioManager.mode
                if (mode > 0 && mode < 8) {
                    if (loggedAudioSkip.compareAndSet(false, true)) {
                        module.log(Log.INFO, TAG, "volume up double click skipped: audio mode=$mode")
                    }
                    return true
                }
            } catch (_: Throwable) {
                // 继续检查音频流
            }
        }
        val anyStreamActive = isAnyAudioStreamActive()
        val active = anyStreamActive ?: try {
            audioManager?.isMusicActive == true
        } catch (_: Throwable) {
            false
        }
        if (active && loggedAudioSkip.compareAndSet(false, true)) {
            module.log(Log.INFO, TAG, "volume up double click skipped: audio stream active")
        }
        return active
    }

    private fun isAnyAudioStreamActive(): Boolean? {
        val audioSystem = try {
            Class.forName("android.media.AudioSystem")
        } catch (_: Throwable) {
            null
        } ?: return null
        val numStreamTypes = try {
            audioSystem.getMethod("getNumStreamTypes").invoke(null) as? Int
        } catch (_: Throwable) {
            null
        } ?: return null
        val isStreamActive = try {
            audioSystem.getMethod(
                "isStreamActive",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        } catch (_: Throwable) {
            null
        } ?: return null
        for (streamType in 0 until numStreamTypes) {
            if (streamType == 1) continue
            val active = try {
                isStreamActive.invoke(null, streamType, 0) as? Boolean ?: false
            } catch (_: Throwable) {
                false
            }
            if (active) return true
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun wakeUp(module: XposedModule, context: Context, function: String) {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val reason = if (function == FUNCTION_LAUNCH_CAMERA) 5 else 4
        if (invokeHiddenWakeUp(powerManager, reason)) return
        try {
            powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "HyperDusk:doubleClickVolumeUp",
            ).apply {
                setReferenceCounted(false)
                acquire(1000L)
            }
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "volume up double click: wakeUp unavailable", t)
        }
    }

    private fun invokeHiddenWakeUp(powerManager: PowerManager, reason: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val threeArgs = try {
            powerManager.javaClass.getMethod(
                "wakeUp",
                Long::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                String::class.java,
            )
        } catch (_: Throwable) {
            null
        }
        if (threeArgs != null) {
            try {
                threeArgs.invoke(powerManager, now, reason, "HyperDusk:doubleClickVolumeUp")
                return true
            } catch (_: Throwable) {
                // 降级尝试单参重载
            }
        }
        val oneArg = try {
            powerManager.javaClass.getMethod("wakeUp", Long::class.javaPrimitiveType!!)
        } catch (_: Throwable) {
            null
        }
        if (oneArg != null) {
            try {
                oneArg.invoke(powerManager, now)
                return true
            } catch (_: Throwable) {
                // 降级使用 WakeLock
            }
        }
        return false
    }

    private object ShortCutActionsBridge {

        @Volatile
        var context: Context? = null
            private set

        @Volatile
        private var instance: Any? = null

        @Volatile
        private var triggerMethod: Method? = null

        fun install(module: XposedModule, classLoader: ClassLoader) {
            val clazz = classLoader.findClassOrNull(CLASS_SHORT_CUT_ACTIONS)
            if (clazz == null) {
                module.log(Log.WARN, TAG, "shortcut bridge skipped, class not found: $CLASS_SHORT_CUT_ACTIONS")
                return
            }
            val getInstance = clazz.findMethodOrNull("getInstance", arrayOf(Context::class.java))
            if (getInstance == null) {
                module.log(Log.WARN, TAG, "shortcut bridge skipped, method not found: $CLASS_SHORT_CUT_ACTIONS#getInstance")
                return
            }
            module.hookMethod(HOOK_GET_SHORT_CUT_ACTIONS, getInstance) { chain ->
                val arg = chain.getArg(0)
                val result = chain.proceed()
                if (arg is Context) {
                    context = arg
                    attachInstance(clazz, result)
                }
                result
            }
        }

        private fun attachInstance(clazz: Class<*>, result: Any?) {
            if (result == null || instance === result) return
            instance = result
            triggerMethod = clazz.findMethodOrNull(
                "triggerFunction",
                arrayOf(
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                    Boolean::class.javaPrimitiveType!!,
                ),
            )
        }

        fun trigger(function: String): Boolean {
            val target = instance ?: return false
            val method = triggerMethod ?: return false
            return try {
                method.invoke(target, function, ACTION_REASON, null, true) as? Boolean ?: false
            } catch (_: Throwable) {
                false
            }
        }
    }
}
