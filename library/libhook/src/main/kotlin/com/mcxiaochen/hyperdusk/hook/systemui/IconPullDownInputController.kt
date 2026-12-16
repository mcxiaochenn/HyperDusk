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
 * 关键架构设计（针对 HyperOS `GestureStubLeft/Right` 的 `MiInputDispatcher: Start penetrate` 机制）：
 *  - 主监听通道命名以 `pip-resize` 结尾（`hyperdusk-icon-pulldown-pip-resize`），
 *    `GestureMonitorSpyWindow` 会自动为其附加 `DO_NOT_PILFER` 标志，使其在屏幕极边缘（0~68px）
 *    经历 `GestureStub` 穿透重发后仍能完整收到后续 `ACTION_DOWN -> ACTION_MOVE -> ACTION_UP` 事件流；
 *  - 辅助截断通道（`hyperdusk-icon-pulldown`）在非穿透区域（68px~24dp）激活时调用 `pilferPointers()`
 *    取消底层桌面滚动。
 */
internal class IconPullDownInputController(
    private val module: XposedModule,
    private val context: Context,
    private val classLoader: ClassLoader,
) {

    interface OverlaySink {
        fun onHomeHorizontalSwipe(deltaPage: Int, uptimeMs: Long)
        fun onActivated(side: EdgePullDownStateMachine.Side, downX: Float, downY: Float, x: Float, y: Float): Boolean
        fun onMove(x: Float, y: Float, vx: Float, vy: Float)
        fun onCommit(x: Float, y: Float, vx: Float, vy: Float)
        fun onCancel(reason: String)
    }

    @Volatile
    var overlaySink: OverlaySink? = null

    private val started = AtomicBoolean(false)
    private val homeGuard = SystemUiHomeGuard(module, context)
    private val vibrator: Vibrator? = context.getSystemService(Vibrator::class.java)

    // 强引用保持（consumer-rules.pro 同步 -keep），防止 R8 消除只写字段导致 InputEventReceiver 被 GC 回收
    @Volatile
    private var primaryMonitorCompat: Any? = null

    @Volatile
    private var primaryProxyRef: Any? = null

    @Volatile
    private var primaryReceiverRef: Any? = null

    @Volatile
    private var pilferMonitorCompat: Any? = null

    @Volatile
    private var rawPilferMonitor: Any? = null

    @Volatile
    private var pilferMethod: Method? = null

    @Volatile
    private var pilferProxyRef: Any? = null

    @Volatile
    private var pilferReceiverRef: Any? = null

    private val stateMachine = EdgePullDownStateMachine(
        canStart = { homeGuard.canTriggerOnCurrentScreen() },
        listener = object : EdgePullDownStateMachine.Listener {
            override fun onHomeHorizontalSwipe(deltaPage: Int, uptimeMs: Long) {
                overlaySink?.onHomeHorizontalSwipe(deltaPage, uptimeMs)
            }

            override fun onActivated(
                side: EdgePullDownStateMachine.Side,
                downTimeMs: Long,
                downX: Float,
                downY: Float,
                x: Float,
                y: Float,
            ) {
                // 先开启通知栏/控制中心抑制守卫，消除与 pilferPointers 之间的竞态窗口
                IconPullDownShadeGuard.onPullDownActive(downTimeMs)
                val accepted = overlaySink?.onActivated(side, downX, downY, x, y) ?: false
                if (!accepted) {
                    IconPullDownShadeGuard.onPullDownRejected()
                    module.log(
                        Log.INFO,
                        TAG,
                        "icon_pulldown: ACTIVE rejected by stage (side=$side, x=${x.toInt()}, y=${y.toInt()})",
                    )
                    return
                }
                val pilfered = pilferPointersSafe()
                performTickHapticIfEnabled()
                module.log(
                    Log.INFO,
                    TAG,
                    "icon_pulldown: ACTIVE(side=$side, x=${x.toInt()}, y=${y.toInt()}, pilfered=$pilfered)",
                )
            }

            override fun onMove(x: Float, y: Float, vx: Float, vy: Float) {
                overlaySink?.onMove(x, y, vx, vy)
            }

            override fun onCommit(x: Float, y: Float, vx: Float, vy: Float) {
                IconPullDownShadeGuard.onPullDownEnded()
                module.log(
                    Log.INFO,
                    TAG,
                    "icon_pulldown: COMMIT(x=${x.toInt()}, y=${y.toInt()}, vy=${vy.toInt()})",
                )
                overlaySink?.onCommit(x, y, vx, vy)
            }

            override fun onCancel(reason: String) {
                IconPullDownShadeGuard.onPullDownEnded()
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
            val getReceiver = monitorCompatCls.findMethodOrNull(
                "getInputReceiver",
                arrayOf(Looper::class.java, Choreographer::class.java, listenerIface),
            )
            if (getReceiver == null) {
                module.log(Log.WARN, TAG, "icon_pulldown: InputMonitorCompat#getInputReceiver not found")
                started.set(false)
                return false
            }

            // 1) 主监听通道（带 pip-resize 后缀自动获得 DO_NOT_PILFER，穿透 GestureStub 后仍存活）
            val primaryCompat = ctor.newInstance(PRIMARY_MONITOR_NAME, Display.DEFAULT_DISPLAY)
            primaryMonitorCompat = primaryCompat
            val primaryProxy = Proxy.newProxyInstance(classLoader, arrayOf(listenerIface)) { _, method, args ->
                if (method.name == "onInputEvent" && args != null && args.isNotEmpty()) {
                    val event = args[0] as? InputEvent
                    if (event is MotionEvent) {
                        dispatchMotionEvent(event)
                    }
                }
                null
            }
            primaryProxyRef = primaryProxy
            primaryReceiverRef = getReceiver.invoke(
                primaryCompat,
                Looper.getMainLooper(),
                Choreographer.getInstance(),
                primaryProxy,
            )

            // 2) 辅助 pilfer 通道（非穿透区激活时用于取消底层桌面手势）
            val pilferCompat = ctor.newInstance(PILFER_MONITOR_NAME, Display.DEFAULT_DISPLAY)
            pilferMonitorCompat = pilferCompat
            val monitorField = monitorCompatCls.findFieldOrNull("mInputMonitor")
            val rawMonitor = monitorField?.get(pilferCompat)
            rawPilferMonitor = rawMonitor
            pilferMethod = rawMonitor?.javaClass?.findMethodOrNull("pilferPointers")
            val pilferProxy = Proxy.newProxyInstance(classLoader, arrayOf(listenerIface)) { _, _, _ -> null }
            pilferProxyRef = pilferProxy
            pilferReceiverRef = getReceiver.invoke(
                pilferCompat,
                Looper.getMainLooper(),
                Choreographer.getInstance(),
                pilferProxy,
            )

            module.log(
                Log.INFO,
                TAG,
                "icon_pulldown: SystemUI InputMonitor started (primary=${primaryReceiverRef != null}, " +
                    "pilferReady=${pilferMethod != null}, pilferRx=${pilferReceiverRef != null})",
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
        val monitor = rawPilferMonitor ?: return false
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
        const val PRIMARY_MONITOR_NAME = "hyperdusk-icon-pulldown-pip-resize"
        const val PILFER_MONITOR_NAME = "hyperdusk-icon-pulldown"
        const val CLASS_INPUT_MONITOR_COMPAT = "com.android.systemui.shared.system.InputMonitorCompat"
        const val CLASS_INPUT_EVENT_LISTENER = "com.android.systemui.shared.system.InputChannelCompat\$InputEventListener"
    }
}
