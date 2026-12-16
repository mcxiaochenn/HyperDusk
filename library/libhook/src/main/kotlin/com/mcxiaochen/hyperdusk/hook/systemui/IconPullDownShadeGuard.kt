package com.mcxiaochen.hyperdusk.hook.systemui

import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findFieldOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedModule
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 图标下沉态期间的控制中心与通知栏防误触守卫（纯 `com.android.systemui` 进程内，零需重启）。
 *
 * 根因：当用户从屏幕极边缘（`0..68px` `GestureStub` 穿透区）上滑触发图标下沉时，
 * 辅助 `pilfer` 通道可能已在穿透阶段失效，导致底层隐藏的 `com.miui.home` 仍持续接收后续向下滑动，
 * 并经由 `ISystemUiProxy#onStatusBarTouchEvent` 或 `ShadeExpansionInteractor` 拉下控制中心/通知栏。
 *
 * 策略：在图标下沉 `ACTIVE` 全周期 + 同一次触摸流（按 `MotionEvent.downTime` 绑定）+ 退出后 380ms 尾流冷却期内，
 * 于 `SystemUI` 4 处精确入口彻底掐断桌面转发触摸与命令式面板展开；一旦退出并过了冷却期，正常下滑 100% 原生放行。
 */
internal object IconPullDownShadeGuard {

    private const val TAG = HyperDuskKeys.TAG
    private const val COOLDOWN_AFTER_END_MS = 380L

    private const val CLASS_LAUNCHER_PROXY_STUB = "com.android.systemui.LauncherProxyService\$1"
    private const val CLASS_CTRL_EVENT_HANDLER =
        "com.miui.systemui.controlcenter.container.ControlCenterEventHandlerImpl"
    private const val CLASS_NPVC_INJECTOR =
        "com.android.systemui.shade.NotificationPanelViewControllerInjector"
    private const val CLASS_SHADE_EXPANSION_INTERACTOR =
        "com.android.systemui.shade.ShadeExpansionInteractor"

    private val installed = AtomicBoolean(false)
    private val active = AtomicBoolean(false)
    private val suppressedDownTime = AtomicLong(Long.MIN_VALUE)
    private val cooldownUntilUptimeMs = AtomicLong(0L)

    fun onPullDownActive(downTimeMs: Long) {
        active.set(true)
        if (downTimeMs > 0L) {
            suppressedDownTime.set(downTimeMs)
        }
        cooldownUntilUptimeMs.set(SystemClock.uptimeMillis() + COOLDOWN_AFTER_END_MS)
    }

    fun onPullDownEnded() {
        active.set(false)
        cooldownUntilUptimeMs.set(SystemClock.uptimeMillis() + COOLDOWN_AFTER_END_MS)
    }

    fun onPullDownRejected() {
        active.set(false)
        suppressedDownTime.set(Long.MIN_VALUE)
        cooldownUntilUptimeMs.set(0L)
    }

    fun shouldSuppress(event: MotionEvent? = null): Boolean {
        if (active.get()) return true
        val lockedDownTime = suppressedDownTime.get()
        if (event != null && lockedDownTime != Long.MIN_VALUE && event.downTime == lockedDownTime) {
            return true
        }
        return SystemClock.uptimeMillis() < cooldownUntilUptimeMs.get()
    }

    fun install(module: XposedModule, classLoader: ClassLoader): String {
        if (!installed.compareAndSet(false, true)) return "already_installed"
        val results = ArrayList<String>(4)

        // 1. Binder 入口拦截 com.miui.home -> ISystemUiProxy#onStatusBarTouchEvent
        val proxyCls = classLoader.findClassOrNull(CLASS_LAUNCHER_PROXY_STUB)
        val shouldIgnoreMethod = proxyCls?.findMethodOrNull(
            "shouldIgnoreEvent",
            arrayOf(MotionEvent::class.java),
        )
        val h1 = if (shouldIgnoreMethod != null) {
            module.hookMethod("systemui:shade_guard:launcher_proxy_ignore", shouldIgnoreMethod) { chain ->
                val event = chain.getArg(0) as? MotionEvent
                if (shouldSuppress(event)) {
                    true
                } else {
                    chain.proceed()
                }
            }
        } else {
            null
        }
        results.add("proxy=${h1 != null}")

        // 2. 控制中心外部展开事件拦截（含残留 handlingExpand 状态机单次 CANCEL 复位）
        val ctrlCls = classLoader.findClassOrNull(CLASS_CTRL_EVENT_HANDLER)
        val ctrlHandleMethod = ctrlCls?.findMethodOrNull(
            "handleExpandEvent",
            arrayOf(MotionEvent::class.java, String::class.java),
        )
        val ctrlHandlingField = ctrlCls?.findFieldOrNull("handlingExpand")
        val ctrlDispatchMethod = ctrlCls?.findMethodOrNull(
            "dispatchTouchEvent",
            arrayOf(MotionEvent::class.java),
        )
        val h2 = if (ctrlHandleMethod != null) {
            module.hookMethod("systemui:shade_guard:control_center_expand", ctrlHandleMethod) { chain ->
                val event = chain.getArg(0) as? MotionEvent
                if (shouldSuppress(event)) {
                    val self = chain.getThisObject()
                    val wasHandling = try {
                        (ctrlHandlingField?.get(self) as? Boolean) == true
                    } catch (_: Throwable) {
                        false
                    }
                    if (wasHandling && event != null && ctrlDispatchMethod != null) {
                        val cancel = MotionEvent.obtain(event)
                        try {
                            cancel.action = MotionEvent.ACTION_CANCEL
                            ctrlDispatchMethod.invoke(self, cancel)
                            ctrlHandlingField?.setBoolean(self, false)
                        } catch (_: Throwable) {
                            // ignore
                        } finally {
                            cancel.recycle()
                        }
                        true
                    } else {
                        false
                    }
                } else {
                    chain.proceed()
                }
            }
        } else {
            null
        }
        results.add("ctrl=${h2 != null}")

        // 3. 通知栏外部触摸事件拦截（含残留 handlingExternalTouch 单次 CANCEL 复位）
        val npvcCls = classLoader.findClassOrNull(CLASS_NPVC_INJECTOR)
        val npvcHandleMethod = npvcCls?.findMethodOrNull(
            "handleExternalTouch",
            arrayOf(MotionEvent::class.java),
        )
        val npvcHandlingField = npvcCls?.findFieldOrNull("handlingExternalTouch")
        val h3 = if (npvcHandleMethod != null) {
            module.hookMethod("systemui:shade_guard:notification_external_touch", npvcHandleMethod) { chain ->
                val event = chain.getArg(0) as? MotionEvent
                if (shouldSuppress(event)) {
                    val self = chain.getThisObject()
                    val wasHandling = try {
                        (npvcHandlingField?.get(self) as? Boolean) == true
                    } catch (_: Throwable) {
                        false
                    }
                    if (wasHandling && event != null) {
                        val prevAction = event.action
                        try {
                            event.action = MotionEvent.ACTION_CANCEL
                            chain.proceed()
                        } finally {
                            event.action = prevAction
                        }
                    }
                    true
                } else {
                    chain.proceed()
                }
            }
        } else {
            null
        }
        results.add("notif=${h3 != null}")

        // 4. 命令式展开通知栏 / 控制中心守卫（拦截 StatusBarManager / CommandQueue 兜底路径）
        val interactorCls = classLoader.findClassOrNull(CLASS_SHADE_EXPANSION_INTERACTOR)
        val expandNotifMethod = interactorCls?.findMethodOrNull("animateExpandNotificationsPanel")
        val expandQsMethod = interactorCls?.findMethodOrNull("animateExpandSettingsPanel")
        val h4a = if (expandNotifMethod != null) {
            module.hookMethod("systemui:shade_guard:animate_expand_notif", expandNotifMethod) { chain ->
                if (shouldSuppress(null)) null else chain.proceed()
            }
        } else {
            null
        }
        val h4b = if (expandQsMethod != null) {
            module.hookMethod("systemui:shade_guard:animate_expand_qs", expandQsMethod) { chain ->
                if (shouldSuppress(null)) null else chain.proceed()
            }
        } else {
            null
        }
        results.add("cmd=${h4a != null && h4b != null}")

        val summary = results.joinToString(", ")
        module.log(Log.INFO, TAG, "icon_pulldown: shade guard installed ($summary)")
        return summary
    }
}
