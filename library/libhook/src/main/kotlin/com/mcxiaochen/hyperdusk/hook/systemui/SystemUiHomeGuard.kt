package com.mcxiaochen.hyperdusk.hook.systemui

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs

/**
 * `SystemUI` 侧低频前台守卫（仅在 `ACTION_DOWN` 落入左右边缘热区时调用）。
 *
 * 确认：
 *  1. 总开关与「图标下沉手势」开关同时开启；
 *  2. 未处于锁屏态；
 *  3. 当前前台顶层 Activity 为 `com.miui.home/com.miui.home.launcher.Launcher`
 *     （天然排除所有第三方 App、`RecentsActivity` 与桌面设置页）。
 */
internal class SystemUiHomeGuard(
    private val context: Context,
) {

    private val keyguardManager: KeyguardManager? =
        context.getSystemService(KeyguardManager::class.java)

    private val activityManager: ActivityManager? =
        context.getSystemService(ActivityManager::class.java)

    fun canTriggerOnCurrentScreen(): Boolean {
        if (!isFeatureEnabledSafe()) return false
        if (isKeyguardLockedSafe()) return false
        return isLauncherForegroundSafe()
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

    @Suppress("DEPRECATION")
    private fun isLauncherForegroundSafe(): Boolean = try {
        val tasks = activityManager?.getRunningTasks(1)
        val top = tasks?.firstOrNull()?.topActivity
        top != null &&
            top.packageName == HyperDuskKeys.PKG_HOME &&
            top.className == LAUNCHER_ACTIVITY_CLASS
    } catch (_: Throwable) {
        false
    }

    private companion object {
        const val LAUNCHER_ACTIVITY_CLASS = "com.miui.home.launcher.Launcher"
    }
}
