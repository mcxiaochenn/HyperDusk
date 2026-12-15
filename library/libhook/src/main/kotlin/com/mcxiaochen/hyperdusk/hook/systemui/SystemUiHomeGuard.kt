package com.mcxiaochen.hyperdusk.hook.systemui

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.Display
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.findFieldOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import io.github.libxposed.api.XposedModule

/**
 * `SystemUI` 侧低频前台守卫（仅在 `ACTION_DOWN` 落入左右边缘热区时调用）。
 *
 * 适配双屏机型（如副屏 `displayId=1` 存在 `SubScreenLauncher`）：
 * 优先通过 `ActivityTaskManager.getService().getFocusedRootTaskInfo()` 读取当前聚焦任务，
 * 兜底扫描 `ActivityManager#getRunningTasks(8)` 中属于主屏 `displayId == 0` 的顶层任务。
 */
internal class SystemUiHomeGuard(
    private val module: XposedModule,
    private val context: Context,
) {

    private val keyguardManager: KeyguardManager? =
        context.getSystemService(KeyguardManager::class.java)

    private val activityManager: ActivityManager? =
        context.getSystemService(ActivityManager::class.java)

    @Volatile
    private var lastRejectLogMs: Long = 0L

    fun canTriggerOnCurrentScreen(): Boolean {
        val enabled = isFeatureEnabledSafe()
        if (!enabled) {
            logRejectThrottled("disabled")
            return false
        }
        val locked = isKeyguardLockedSafe()
        if (locked) {
            logRejectThrottled("keyguard_locked")
            return false
        }
        val top = resolveDisplay0TopActivity()
        val isHome = top != null &&
            top.packageName == HyperDuskKeys.PKG_HOME &&
            top.className == LAUNCHER_ACTIVITY_CLASS
        if (!isHome) {
            logRejectThrottled("top=${top?.flattenToShortString() ?: "null"}")
        }
        return isHome
    }

    private fun isFeatureEnabledSafe(): Boolean = try {
        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_ICON_PULLDOWN)
    } catch (_: Throwable) {
        false
    }

    private fun isKeyguardLockedSafe(): Boolean = try {
        keyguardManager?.isKeyguardLocked == true
    } catch (_: Throwable) {
        true
    }

    private fun resolveDisplay0TopActivity(): ComponentName? {
        resolveFromActivityTaskManager()?.let { return it }
        return resolveFromRunningTasks()
    }

    private fun resolveFromActivityTaskManager(): ComponentName? = try {
        val atmCls = Class.forName("android.app.ActivityTaskManager")
        val service = atmCls.findMethodOrNull("getService")?.invoke(null) ?: return null
        val info = service.javaClass.findMethodOrNull("getFocusedRootTaskInfo")?.invoke(service) ?: return null
        val displayId = (info.javaClass.findFieldOrNull("displayId")?.get(info) as? Int) ?: Display.DEFAULT_DISPLAY
        if (displayId != Display.DEFAULT_DISPLAY) return null
        info.javaClass.findFieldOrNull("topActivity")?.get(info) as? ComponentName
    } catch (_: Throwable) {
        null
    }

    @Suppress("DEPRECATION")
    private fun resolveFromRunningTasks(): ComponentName? = try {
        val tasks = activityManager?.getRunningTasks(8) ?: return null
        for (task in tasks) {
            val displayId = try {
                task.javaClass.findFieldOrNull("displayId")?.get(task) as? Int
            } catch (_: Throwable) {
                null
            }
            if (displayId != null && displayId != Display.DEFAULT_DISPLAY) continue
            val top = task.topActivity ?: continue
            if (top.packageName == SUBSCREEN_PACKAGE) continue
            return top
        }
        null
    } catch (_: Throwable) {
        null
    }

    private fun logRejectThrottled(reason: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastRejectLogMs >= 3000L) {
            lastRejectLogMs = now
            module.log(Log.INFO, HyperDuskKeys.TAG, "icon_pulldown: guard skipped ($reason)")
        }
    }

    private companion object {
        const val LAUNCHER_ACTIVITY_CLASS = "com.miui.home.launcher.Launcher"
        const val SUBSCREEN_PACKAGE = "com.xiaomi.subscreencenter"
    }
}
