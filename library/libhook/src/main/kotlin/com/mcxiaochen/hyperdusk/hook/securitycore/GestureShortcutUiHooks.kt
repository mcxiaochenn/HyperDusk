package com.mcxiaochen.hyperdusk.hook.securitycore

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedModule
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 在系统设置「快捷手势」页的 `advanced_gesture` 分类中注入「双击音量上键」入口行。
 *
 * Fragment 类名被混淆，因此通过页面 XML 中的稳定 preference key 识别目标 Fragment，
 * 使用 `miuix.preference.TextPreference#h(String)` 设置右侧功能标题，并动态 Hook
 * Fragment#onResume 防止页面刷新将右文本重置。
 */
internal object GestureShortcutUiHooks {

    private const val TAG = HyperDuskKeys.TAG
    private const val HOOK_ID = "securitycore:GestureShortcutActivity#onCreate"
    private const val HOOK_ID_RESUME = "securitycore:GestureShortcutActivity#onResume"
    private const val HOOK_ID_FRAGMENT_ON_RESUME = "securitycore:GestureShortcutSettingsFragment#onResume"

    /** 插入到 `advanced_gesture` 分组索引 1（双击电源键之后、背部轻敲之前）。 */
    private const val ROW_TARGET_INDEX = 1

    private const val MAX_ATTEMPTS = 25
    private const val RETRY_DELAY_MS = 16L

    private val loggedInjected = AtomicBoolean(false)
    private val loggedPageMissing = AtomicBoolean(false)
    private val loggedRowFailure = AtomicBoolean(false)
    private val loggedSummaryRefreshed = AtomicBoolean(false)
    private val fragmentResumeHookInstalled = AtomicBoolean(false)

    fun install(module: XposedModule, classLoader: ClassLoader, international: Boolean) {
        if (international) {
            module.log(
                Log.INFO,
                TAG,
                "gesture row injection skipped: international build",
            )
            return
        }
        val activityClass = classLoader.findClassOrNull(SecurityCoreHooks.CLASS_GESTURE_SHORTCUT_ACTIVITY)
        if (activityClass == null) {
            module.log(
                Log.WARN,
                TAG,
                "gesture row injection skipped, activity not found: ${SecurityCoreHooks.CLASS_GESTURE_SHORTCUT_ACTIVITY}",
            )
            return
        }
        val onCreate = activityClass.findMethodOrNull("onCreate", arrayOf(Bundle::class.java))
        if (onCreate == null) {
            module.log(Log.WARN, TAG, "gesture row injection skipped, onCreate not found")
            return
        }
        module.hookMethod(HOOK_ID, onCreate) { chain ->
            val result = chain.proceed()
            try {
                val activity = chain.getThisObject() as? Activity
                if (activity != null) {
                    scheduleInjection(module, classLoader, activity)
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "gesture row injection schedule failed", t)
            }
            result
        }
        installResumeHook(module, classLoader, activityClass)
    }

    private fun installResumeHook(module: XposedModule, classLoader: ClassLoader, activityClass: Class<*>) {
        val onResume = activityClass.findMethodOrNull("onResume")
        if (onResume == null) {
            module.log(Log.WARN, TAG, "gesture summary refresh skipped, onResume not found")
            return
        }
        module.hookMethod(HOOK_ID_RESUME, onResume) { chain ->
            val result = chain.proceed()
            try {
                val activity = chain.getThisObject() as? Activity
                if (activity != null &&
                    activity.javaClass.name == SecurityCoreHooks.CLASS_GESTURE_SHORTCUT_ACTIVITY
                ) {
                    scheduleSummaryRefresh(module, classLoader, activity)
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "gesture summary refresh schedule failed", t)
            }
            result
        }
    }

    private fun scheduleInjection(module: XposedModule, classLoader: ClassLoader, activity: Activity) {
        val handler = Handler(Looper.getMainLooper())
        var attempt = 0
        val task = object : Runnable {
            override fun run() {
                attempt++
                if (activity.isFinishing || activity.isDestroyed) return
                val done = try {
                    tryInjectRow(module, classLoader, activity)
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "gesture row injection failed", t)
                    true
                }
                if (!done && attempt < MAX_ATTEMPTS) {
                    handler.postDelayed(this, RETRY_DELAY_MS)
                } else if (!done && loggedPageMissing.compareAndSet(false, true)) {
                    module.log(
                        Log.WARN,
                        TAG,
                        "gesture shortcut page fragment not found after $attempt attempts, row not injected",
                    )
                }
            }
        }
        handler.post(task)
    }

    private fun scheduleSummaryRefresh(module: XposedModule, classLoader: ClassLoader, activity: Activity) {
        val handler = Handler(Looper.getMainLooper())
        var attempt = 0
        val task = object : Runnable {
            override fun run() {
                attempt++
                if (activity.isFinishing || activity.isDestroyed) return
                val done = try {
                    tryRefreshRowSummary(module, classLoader, activity)
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "gesture row summary refresh failed", t)
                    true
                }
                if (!done && attempt < MAX_ATTEMPTS) {
                    handler.postDelayed(this, RETRY_DELAY_MS)
                }
            }
        }
        handler.post(task)
    }

    private fun tryRefreshRowSummary(module: XposedModule, classLoader: ClassLoader, activity: Activity): Boolean {
        val fragment = SecurityCoreHooks.findContentFragment(classLoader, activity) ?: return false
        if (SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.PREF_KEY_FUNCTION_SHORTCUT) == null) {
            return false
        }
        if (!HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_VOLUME_UP_DOUBLE_CLICK)) {
            val existing = SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.ROW_KEY_VOLUME_UP)
            if (existing != null) {
                setProperty(existing, listOf("setVisible"), false)
                ScReflect.call(existing, listOf("notifyChanged"))
            }
            return true
        }
        var row = SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.ROW_KEY_VOLUME_UP)
        if (row == null) {
            if (!tryInjectRow(module, classLoader, activity)) return false
            row = SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.ROW_KEY_VOLUME_UP)
        }
        if (row != null) {
            setProperty(row, listOf("setVisible"), true)
            refreshRow(module, classLoader, fragment, activity)
        }
        return true
    }

    private fun refreshRow(
        module: XposedModule,
        classLoader: ClassLoader,
        fragment: Any?,
        context: Context,
    ) {
        val row = SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.ROW_KEY_VOLUME_UP) ?: return
        updateRowFunctionText(module, classLoader, context, row)
        val category = SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.PREF_KEY_ADVANCED_GESTURE)
        if (category != null) {
            SecurityCoreHooks.movePreferenceToIndex(module, category, row, ROW_TARGET_INDEX)
        }
    }

    private fun updateRowFunctionText(
        module: XposedModule,
        classLoader: ClassLoader,
        context: Context,
        row: Any?,
    ) {
        if (row == null) return
        val rawFunction = SecurityCoreHooks.readSystemString(
            classLoader,
            context,
            SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP,
        )
        val title = SecurityCoreHooks.functionTitle(context, rawFunction)
        val viaRightText = setProperty(row, listOf("h"), title)
        if (!viaRightText) {
            setProperty(row, listOf("setSummary"), title)
        }
        ScReflect.call(row, listOf("notifyChanged"))
        if (loggedSummaryRefreshed.compareAndSet(false, true)) {
            module.log(
                Log.INFO,
                TAG,
                "gesture row text = \"$title\" (raw=$rawFunction, rightText=$viaRightText)",
            )
        }
    }

    private fun installFragmentResumeHook(module: XposedModule, fragment: Any) {
        if (fragmentResumeHookInstalled.get()) return
        synchronized(this) {
            if (fragmentResumeHookInstalled.get()) return
            val onResume = fragment.javaClass.findMethodOrNull("onResume")
            if (onResume == null) {
                module.log(Log.WARN, TAG, "gesture fragment onResume hook skipped: method not found")
                return
            }
            module.hookMethod(HOOK_ID_FRAGMENT_ON_RESUME, onResume) { chain ->
                val result = chain.proceed()
                try {
                    val pageFragment = chain.getThisObject()
                    val context = pageFragment?.let {
                        ScReflect.call(it, listOf("getContext")) as? Context
                            ?: ScReflect.call(it, listOf("getActivity")) as? Context
                    }
                    val fragmentClassLoader = pageFragment?.javaClass?.classLoader
                    if (pageFragment != null && context != null && fragmentClassLoader != null &&
                        SecurityCoreHooks.findPreference(pageFragment, SecurityCoreHooks.PREF_KEY_FUNCTION_SHORTCUT) != null &&
                        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_VOLUME_UP_DOUBLE_CLICK)
                    ) {
                        refreshRow(module, fragmentClassLoader, pageFragment, context)
                    }
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "gesture row refresh on fragment resume failed", t)
                }
                result
            }
            fragmentResumeHookInstalled.set(true)
            module.log(Log.INFO, TAG, "gesture fragment onResume hook installed on ${fragment.javaClass.name}")
        }
    }

    private fun tryInjectRow(module: XposedModule, classLoader: ClassLoader, activity: Activity): Boolean {
        val fragment = SecurityCoreHooks.findContentFragment(classLoader, activity) ?: return false
        if (SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.PREF_KEY_FUNCTION_SHORTCUT) == null) {
            return false
        }
        if (!HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_VOLUME_UP_DOUBLE_CLICK)) {
            return true
        }
        if (SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.ROW_KEY_VOLUME_UP) != null) return true

        val category = SecurityCoreHooks.findPreference(fragment, SecurityCoreHooks.PREF_KEY_ADVANCED_GESTURE)
        if (category == null) {
            if (loggedRowFailure.compareAndSet(false, true)) {
                module.log(Log.WARN, TAG, "advanced_gesture category not found, row not injected")
            }
            return true
        }

        val row = SecurityCoreHooks.createTextPreference(classLoader, activity)
        if (row == null) {
            if (loggedRowFailure.compareAndSet(false, true)) {
                module.log(Log.WARN, TAG, "cannot create preference row (TextPreference not found)")
            }
            return true
        }

        val title = SecurityCoreHooks.localized("双击音量上键", "Double-tap Volume up")
        val intent = Intent()
            .setClassName(
                SecurityCoreHooks.PKG_SECURITYCORE,
                SecurityCoreHooks.CLASS_DOUBLE_CLICK_POWER_KEY_ACTIVITY,
            )
            .putExtra(SecurityCoreHooks.EXTRA_TARGET_KEY, SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP)

        val configured = setProperty(row, listOf("setKey"), SecurityCoreHooks.ROW_KEY_VOLUME_UP) &&
            setProperty(row, listOf("setTitle"), title) &&
            setProperty(row, listOf("setIntent"), intent)
        if (!configured) {
            if (loggedRowFailure.compareAndSet(false, true)) {
                module.log(Log.WARN, TAG, "preference row API not found (setKey/setTitle/setIntent), row not injected")
            }
            return true
        }

        if (!SecurityCoreHooks.addPreference(category, row)) {
            if (loggedRowFailure.compareAndSet(false, true)) {
                module.log(Log.WARN, TAG, "addPreference failed, row not injected")
            }
            return true
        }

        if (!SecurityCoreHooks.movePreferenceToIndex(module, category, row, ROW_TARGET_INDEX)) {
            module.log(Log.WARN, TAG, "move new row to index $ROW_TARGET_INDEX failed, keep appended position")
        }
        updateRowFunctionText(module, classLoader, activity, row)
        installFragmentResumeHook(module, fragment)

        if (loggedInjected.compareAndSet(false, true)) {
            module.log(
                Log.INFO,
                TAG,
                "gesture shortcut row injected: \"$title\" -> ${SecurityCoreHooks.CLASS_DOUBLE_CLICK_POWER_KEY_ACTIVITY} " +
                    "(extra=${SecurityCoreHooks.EXTRA_TARGET_KEY})",
            )
        }
        return true
    }

    private fun setProperty(target: Any, names: List<String>, vararg args: Any?): Boolean {
        val method = ScReflect.findInstanceMethod(target.javaClass, names, args) ?: return false
        return try {
            method.invoke(target, *args)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
