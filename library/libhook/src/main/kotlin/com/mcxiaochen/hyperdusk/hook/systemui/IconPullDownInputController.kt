package com.mcxiaochen.hyperdusk.hook.systemui

import android.content.Context
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.InputEvent
import android.view.MotionEvent
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findFieldOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `SystemUI` 侧边缘上滑输入监控控制器（Phase 3）。
 *
 * 复用 `com.android.systemui.shared.system.InputMonitorCompat` 监听 Display 0 触摸流；
 * 当 [EdgePullDownStateMachine] 判定进入 `ACTIVE` 时，立即调用 `pilferPointers()` 压过
 * `GestureStubLeft/Right` 与桌面原生翻页，触发轻触震动并转发给 [OverlaySink]（Phase 4 接入浮层）。
 */
internal class IconPullDownInputController(
    private val module: XposedModule,
    private val context: Context,
    private val classLoader: ClassLoader,
) {

    interface OverlaySink {
        fun onActivated(side: EdgePullDownStateMachine.Side, x: Float, y: Float)
        fun onMove(x: Float, y: Float)
        fun onCommit(x: Float, y: Float)
        fun onCancel(reason: String)
    }

    @Volatile
    var overlaySink: OverlaySink? = null

    private val started = AtomicBoolean(false)
    private val homeGuard = SystemUiHomeGuard(module, context)
    private val vibrator: Vibrator? = context.getSystemService(Vibrator::class.java)

    // 强引用保持（consumer-rules.pro 同步 -keep），防止 R8 消除只写字段导致 InputEventReceiver 被 GC 回收关闭通道
    @Volatile
    private var inputMonitorCompat: Any? = null

    @Volatile
    private var rawInputMonitor: Any? = null

    @Volatile
    private var pilferMethod: Method? = null

    @Volatile
    private var listenerProxyRef: Any? = null

    @Volatile
    private var receiverRef: Any? = null

    private val stateMachine = EdgePullDownStateMachine(
        canStart = { homeGuard.canTriggerOnCurrentScreen() },
        listener = object : EdgePullDownStateMachine.Listener {
            override fun onActivated(side: EdgePullDownStateMachine.Side, x: Float, y: Float) {
                val pilfered = pilferPointersSafe()
                performTickHapticIfEnabled()
                module.log(
                    Log.INFO,
                    TAG,
                    "icon_pulldown: ACTIVE(side=$side, x=${x.toInt()}, y=${y.toInt()}, pilfered=$pilfered)",
                )
                overlaySink?.onActivated(side, x, y)
            }

            override fun onMove(x: Float, y: Float) {
                overlaySink?.onMove(x, y)
            }

            override fun onCommit(x: Float, y: Float) {
                module.log(
                    Log.INFO,
                    TAG,
                    "icon_pulldown: COMMIT(x=${x.toInt()}, y=${y.toInt()})",
                )
                overlaySink?.onCommit(x, y)
            }

            override fun onCancel(reason: String) {
                module.log(
                    Log.INFO,
                    TAG,
                    "icon_pulldown: CANCEL(reason=$reason)",
                )
                overlaySink?.onCancel(reason)
            }
        },
    )

    fun start(): Boolean {
        if (!started.compareAndSet(false, true)) return true
        return try {
            val monitorCompatCls = classLoader.findClassOrNull(CLASS_INPUT_MONITOR_COMPAT)
            val listenerIface = classLoader.findClassOrNull(CLASS_INPUT_EVENT_LISTENER)
            if (monitorCompatCls == null || listenerIface == null) {
                module.log(
                    Log.WARN,
                    TAG,
                    "icon_pulldown: InputMonitorCompat or InputEventListener not found in SystemUI",
                )
                started.set(false)
                return false
            }

            val ctor = monitorCompatCls.getConstructor(String::class.java, Int::class.javaPrimitiveType)
            val compat = ctor.newInstance(MONITOR_NAME, Display.DEFAULT_DISPLAY)
            inputMonitorCompat = compat

            val monitorField = monitorCompatCls.findFieldOrNull("mInputMonitor")
            val rawMonitor = monitorField?.get(compat)
            rawInputMonitor = rawMonitor
            pilferMethod = rawMonitor?.javaClass?.findMethodOrNull("pilferPointers")

            val getReceiver = monitorCompatCls.findMethodOrNull(
                "getInputReceiver",
                arrayOf(Looper::class.java, Choreographer::class.java, listenerIface),
            )
            if (getReceiver == null) {
                module.log(Log.WARN, TAG, "icon_pulldown: InputMonitorCompat#getInputReceiver not found")
                started.set(false)
                return false
            }

            val proxy = Proxy.newProxyInstance(classLoader, arrayOf(listenerIface)) { _, method, args ->
                if (method.name == "onInputEvent" && args != null && args.isNotEmpty()) {
                    val event = args[0] as? InputEvent
                    if (event is MotionEvent) {
                        dispatchMotionEvent(event)
                    }
                }
                null
            }

            listenerProxyRef = proxy
            val receiver = getReceiver.invoke(compat, Looper.getMainLooper(), Choreographer.getInstance(), proxy)
            receiverRef = receiver
            module.log(
                Log.INFO,
                TAG,
                "icon_pulldown: SystemUI InputMonitor started (pilferReady=${pilferMethod != null}, " +
                    "compat=${inputMonitorCompat != null}, receiver=${receiverRef != null}, " +
                    "proxy=${listenerProxyRef != null})",
            )
            true
        } catch (t: Throwable) {
            started.set(false)
            module.log(Log.ERROR, TAG, "icon_pulldown: failed to start SystemUI InputMonitor", t)
            false
        }
    }

    private fun dispatchMotionEvent(event: MotionEvent) {
        val dm = context.resources.displayMetrics
        stateMachine.onMotionEvent(event, dm.widthPixels, dm.heightPixels, dm.density)
    }

    private fun pilferPointersSafe(): Boolean {
        val monitor = rawInputMonitor ?: return false
        val method = pilferMethod ?: return false
        return try {
            method.invoke(monitor)
            true
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: pilferPointers failed", t)
            false
        }
    }

    private fun performTickHapticIfEnabled() {
        val hapticEnabled = try {
            HyperDuskPrefs.getBoolean(HyperDuskKeys.PREF_ICON_PULLDOWN_HAPTIC, true)
        } catch (_: Throwable) {
            true
        }
        if (!hapticEnabled) return
        try {
            vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } catch (_: Throwable) {
            // 忽略无震动权限或硬件异常
        }
    }

    private companion object {
        const val TAG = HyperDuskKeys.TAG
        const val MONITOR_NAME = "hyperdusk-icon-pulldown"
        const val CLASS_INPUT_MONITOR_COMPAT = "com.android.systemui.shared.system.InputMonitorCompat"
        const val CLASS_INPUT_EVENT_LISTENER = "com.android.systemui.shared.system.InputChannelCompat\$InputEventListener"
    }
}
