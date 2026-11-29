package com.mcxiaochen.hyperdusk.hook.securitycore

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 复用系统「双击电源键」二级选择页作为「双击音量上键」的选项配置页。
 *
 * 当启动 Intent 携带 `hyperdusk_target_key=hyperdusk_double_click_volume_up` 时：
 *  1. 改写页面标题为「双击音量上键」；
 *  2. `onResume` 时按自定义 key 回显选中状态；
 *  3. 拦截 Fragment 写入方法，将新动作写入自定义 key，避免污染原生 `double_click_power_key`。
 */
internal object DoubleClickPowerKeyUiHooks {

    private const val TAG = HyperDuskKeys.TAG
    private const val HOOK_ID_PAGE_ON_CREATE = "securitycore:DoubleClickPowerKeySettingsActivity#onCreate"
    private const val HOOK_ID_FRAGMENT_ON_RESUME = "securitycore:DoubleClickPowerKeyFragment#onResume"
    private const val HOOK_ID_FRAGMENT_WRITE = "securitycore:DoubleClickPowerKeyFragment#writeSettings"

    private const val MAX_ATTEMPTS = 25
    private const val RETRY_DELAY_MS = 16L

    private val fragmentHooksInstalled = AtomicBoolean(false)
    private val loggedTitle = AtomicBoolean(false)
    private val loggedSelection = AtomicBoolean(false)
    private val loggedWrite = AtomicBoolean(false)
    private val loggedPageMissing = AtomicBoolean(false)

    fun install(module: XposedModule, classLoader: ClassLoader) {
        installPageHook(module, classLoader)
        val candidate = classLoader.findClassOrNull(SecurityCoreHooks.CANDIDATE_DOUBLE_CLICK_FRAGMENT_CLASS)
        if (candidate != null && looksLikeDoubleClickFragmentClass(candidate)) {
            installFragmentHooks(module, classLoader, candidate)
        } else {
            module.log(
                Log.WARN,
                TAG,
                "double click fragment candidate " +
                    "${SecurityCoreHooks.CANDIDATE_DOUBLE_CLICK_FRAGMENT_CLASS} missing or guard failed; " +
                    "will install hooks from the live fragment class on first page open",
            )
        }
    }

    private fun installPageHook(module: XposedModule, classLoader: ClassLoader) {
        val activityClass = classLoader.findClassOrNull(SecurityCoreHooks.CLASS_DOUBLE_CLICK_POWER_KEY_ACTIVITY)
        if (activityClass == null) {
            module.log(
                Log.WARN,
                TAG,
                "double click page hook skipped, activity not found: " +
                    SecurityCoreHooks.CLASS_DOUBLE_CLICK_POWER_KEY_ACTIVITY,
            )
            return
        }
        val onCreate = activityClass.findMethodOrNull("onCreate", arrayOf(Bundle::class.java))
        if (onCreate == null) {
            module.log(Log.WARN, TAG, "double click page hook skipped, onCreate not found")
            return
        }
        module.hookMethod(HOOK_ID_PAGE_ON_CREATE, onCreate) { chain ->
            val result = chain.proceed()
            try {
                val activity = chain.getThisObject() as? Activity
                if (activity != null && targetKeyOf(activity) == SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP) {
                    activity.setTitle(SecurityCoreHooks.localized("双击音量上键", "Double-tap Volume up"))
                    if (loggedTitle.compareAndSet(false, true)) {
                        module.log(Log.INFO, TAG, "double click page reused as volume-up page (title overridden)")
                    }
                    schedulePageAdjust(module, classLoader, activity)
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "double click page title override failed", t)
            }
            result
        }
    }

    private fun schedulePageAdjust(module: XposedModule, classLoader: ClassLoader, activity: Activity) {
        val handler = Handler(Looper.getMainLooper())
        var attempt = 0
        val task = object : Runnable {
            override fun run() {
                attempt++
                if (activity.isFinishing || activity.isDestroyed) return
                val done = try {
                    adjustPage(module, classLoader, activity)
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "double click page adjust failed", t)
                    true
                }
                if (!done && attempt < MAX_ATTEMPTS) {
                    handler.postDelayed(this, RETRY_DELAY_MS)
                } else if (!done && loggedPageMissing.compareAndSet(false, true)) {
                    module.log(
                        Log.WARN,
                        TAG,
                        "double click page fragment not found after $attempt attempts",
                    )
                }
            }
        }
        handler.post(task)
    }

    private fun adjustPage(module: XposedModule, classLoader: ClassLoader, activity: Activity): Boolean {
        val fragment = SecurityCoreHooks.findContentFragment(classLoader, activity) ?: return false
        if (!looksLikeDoubleClickFragment(classLoader, fragment)) return false
        installFragmentHooks(module, classLoader, fragment.javaClass)
        applySelectedFunction(module, classLoader, fragment)
        return true
    }

    private fun installFragmentHooks(module: XposedModule, classLoader: ClassLoader, fragmentClass: Class<*>) {
        if (fragmentHooksInstalled.get()) return
        synchronized(this) {
            if (fragmentHooksInstalled.get()) return
            val onResume = fragmentClass.findMethodOrNull("onResume")
            if (onResume == null) {
                module.log(Log.WARN, TAG, "double click fragment onResume not found: ${fragmentClass.name}")
                return
            }
            val writeMethod = resolveWriteMethod(fragmentClass)
            if (writeMethod == null) {
                module.log(
                    Log.WARN,
                    TAG,
                    "double click fragment write method (String,String,String) not found: ${fragmentClass.name}",
                )
                return
            }

            module.hookMethod(HOOK_ID_FRAGMENT_ON_RESUME, onResume) { chain ->
                val result = chain.proceed()
                try {
                    val fragment = chain.getThisObject()
                    if (targetKeyOfFragment(fragment) == SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP) {
                        applySelectedFunction(module, classLoader, fragment)
                    }
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "double click fragment onResume adjust failed", t)
                }
                result
            }

            module.hookMethod(HOOK_ID_FRAGMENT_WRITE, writeMethod) { chain ->
                val fragment = chain.getThisObject()
                val targetKey = try {
                    targetKeyOfFragment(fragment)
                } catch (_: Throwable) {
                    null
                }
                if (targetKey != SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP) {
                    chain.proceed()
                } else {
                    try {
                        redirectWrite(module, classLoader, fragment, chain)
                    } catch (t: Throwable) {
                        module.log(Log.WARN, TAG, "redirect write failed, original write suppressed", t)
                        null
                    }
                }
            }

            fragmentHooksInstalled.set(true)
            module.log(Log.INFO, TAG, "double click fragment hooks installed on ${fragmentClass.name}")
        }
    }

    private fun redirectWrite(
        module: XposedModule,
        classLoader: ClassLoader,
        fragment: Any?,
        chain: XposedInterface.Chain,
    ) {
        val function = chain.getArg(0) as? String ?: return
        val context = fragmentContext(fragment) ?: return
        val displayKey = chain.getArg(1) as? String
        val displayValue = chain.getArg(2) as? String

        val written = SecurityCoreHooks.writeSystemString(
            classLoader,
            context,
            SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP,
            function,
        )
        if (displayKey != null && displayValue != null) {
            SecurityCoreHooks.writeSystemString(classLoader, context, displayKey, displayValue)
        }
        if (written && loggedWrite.compareAndSet(false, true)) {
            module.log(
                Log.INFO,
                TAG,
                "write redirected: double_click_power_key -> ${SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP} " +
                    "(function=$function)",
            )
        }
    }

    private fun applySelectedFunction(module: XposedModule, classLoader: ClassLoader, fragment: Any?) {
        val context = fragmentContext(fragment) ?: return
        val list = findSingleChoiceList(classLoader, fragment) ?: return
        val raw = SecurityCoreHooks.readSystemString(
            classLoader,
            context,
            SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP,
        )?.trim().orEmpty()
        val availableKeys = list.mapNotNull { ScReflect.call(it, listOf("getKey")) as? String }
        val effective = if (raw.isNotEmpty() && availableKeys.contains(raw)) raw else SecurityCoreHooks.FUNCTION_NONE
        for (preference in list) {
            val key = ScReflect.call(preference, listOf("getKey")) as? String
            try {
                ScReflect.call(preference, listOf("setChecked"), key == effective)
            } catch (_: Throwable) {
                // 单个选项失败不影响其余选项
            }
        }
        if (loggedSelection.compareAndSet(false, true)) {
            module.log(
                Log.INFO,
                TAG,
                "selection restored from ${SecurityCoreHooks.SETTINGS_KEY_VOLUME_UP}: $effective",
            )
        }
    }

    private fun looksLikeDoubleClickFragmentClass(clazz: Class<*>): Boolean {
        if (!SecurityCoreHooks.isPreferenceFragment(clazz)) return false
        if (resolveWriteMethod(clazz) == null) return false
        return clazz.declaredMethods.any { it.name == "onResume" && it.parameterCount == 0 }
    }

    private fun looksLikeDoubleClickFragment(classLoader: ClassLoader, fragment: Any): Boolean {
        val clazz = fragment.javaClass
        if (!SecurityCoreHooks.isPreferenceFragment(clazz)) return false
        if (resolveWriteMethod(clazz) == null) return false
        return findSingleChoiceList(classLoader, fragment) != null
    }

    private fun resolveWriteMethod(clazz: Class<*>): Method? {
        val stringTriple = arrayOf(String::class.java, String::class.java, String::class.java)
        clazz.declaredMethods.firstOrNull { method ->
            method.name == "r" &&
                method.returnType == Void.TYPE &&
                method.parameterCount == 3 &&
                method.parameterTypes.contentEquals(stringTriple)
        }?.let { return it }
        return clazz.declaredMethods.firstOrNull { method ->
            method.returnType == Void.TYPE &&
                method.parameterCount == 3 &&
                method.parameterTypes.contentEquals(stringTriple)
        }
    }

    private fun findSingleChoiceList(classLoader: ClassLoader, fragment: Any?): List<*>? {
        if (fragment == null) return null
        val singleChoiceClass = classLoader.findClassOrNull(SecurityCoreHooks.CLASS_SINGLE_CHOICE_PREFERENCE)
        val known = ScReflect.fieldValue(fragment, "f")
        if (known is List<*> && known.isNotEmpty() &&
            (singleChoiceClass == null || known.any { singleChoiceClass.isInstance(it) })
        ) {
            return known
        }
        if (singleChoiceClass == null) return null
        val byContent = ScReflect.firstFieldValue(fragment) { _, value ->
            value is List<*> && value.any { singleChoiceClass.isInstance(it) }
        }
        return byContent as? List<*>
    }

    private fun targetKeyOf(activity: Activity): String? =
        activity.intent?.getStringExtra(SecurityCoreHooks.EXTRA_TARGET_KEY)

    private fun targetKeyOfFragment(fragment: Any?): String? {
        val activity = ScReflect.call(fragment, listOf("getActivity")) as? Activity ?: return null
        return targetKeyOf(activity)
    }

    private fun fragmentContext(fragment: Any?): Context? =
        ScReflect.call(fragment, listOf("getContext")) as? Context
            ?: ScReflect.call(fragment, listOf("getActivity")) as? Context
}
