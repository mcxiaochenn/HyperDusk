package com.mcxiaochen.hyperdusk.hook.securitycore

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import io.github.libxposed.api.XposedModule
import java.util.Locale

/**
 * `com.miui.securitycore` 进程 Hook 协调器与 Preference 通用操作封装。
 *
 * 采用「稳定 Activity 类名 + 运行时 Fragment / PreferenceKey 发现 + 结构守卫」的策略，
 * 避免强依赖 R8 混淆类名；每项子功能安装均独立兜底隔离。
 */
internal object SecurityCoreHooks {

    private const val TAG = HyperDuskKeys.TAG

    const val PKG_SECURITYCORE = HyperDuskKeys.PKG_SECURITYCORE

    // 未混淆的稳定 Activity 锚点
    const val CLASS_GESTURE_SHORTCUT_ACTIVITY = "com.miui.miinput.gesture.GestureShortcutActivity"
    const val CLASS_DOUBLE_CLICK_POWER_KEY_ACTIVITY =
        "com.miui.miinput.gesture.powerkey.DoubleClickPowerKeySettingsActivity"

    // 混淆类名候选（仅作为查找起点，必须配合结构守卫校验）
    const val CANDIDATE_DOUBLE_CLICK_FRAGMENT_CLASS = "j2.b"
    val CANDIDATE_SHORTCUT_UTIL_CLASSES = listOf("f2.t", "p030f2.t")

    const val SETTINGS_KEY_VOLUME_UP = HyperDuskKeys.SETTING_VOLUME_UP_DOUBLE_CLICK
    const val ROW_KEY_VOLUME_UP = HyperDuskKeys.SETTING_VOLUME_UP_DOUBLE_CLICK
    const val EXTRA_TARGET_KEY = "hyperdusk_target_key"

    const val PREF_KEY_ADVANCED_GESTURE = "advanced_gesture"
    const val PREF_KEY_FUNCTION_SHORTCUT = "function_shortcut"
    const val PREF_KEY_BACK_DOUBLE_TAP = HyperDuskKeys.SETTING_BACK_DOUBLE_TAP
    const val PREF_KEY_BACK_TRIPLE_TAP = HyperDuskKeys.SETTING_BACK_TRIPLE_TAP

    const val FUNCTION_NONE = "none"
    const val FUNCTION_TURN_ON_TORCH = "turn_on_torch"
    const val FUNCTION_SCREEN_SHOT = "screen_shot"

    const val CLASS_PREFERENCE = "androidx.preference.Preference"
    const val CLASS_FRAGMENT = "androidx.fragment.app.Fragment"
    const val CLASS_TEXT_PREFERENCE = "miuix.preference.TextPreference"
    const val CLASS_SINGLE_CHOICE_PREFERENCE = "miuix.preference.SingleChoicePreference"

    private val PREFERENCE_FRAGMENT_BASES = setOf(
        "androidx.preference.z",
        "miuix.preference.x",
        "androidx.preference.PreferenceFragmentCompat",
    )

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val international = isInternationalBuild(classLoader)
        module.log(
            Log.INFO,
            TAG,
            "installing securitycore gesture UI hooks (international=$international)",
        )
        safely(module, "gesture shortcut page") {
            GestureShortcutUiHooks.install(module, classLoader, international)
        }
        safely(module, "double click power key page") {
            DoubleClickPowerKeyUiHooks.install(module, classLoader)
        }
        safely(module, "back tap torch option") {
            BackTapTorchOptionHook.install(module, classLoader)
        }
        module.log(Log.INFO, TAG, "securitycore gesture UI hooks installed")
    }

    private fun safely(module: XposedModule, name: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "securitycore hook install failed: $name", t)
        }
    }

    /** 按参数与返回值签名定位 FragmentManager#findFragmentById(int)，兼容混淆后的方法名。 */
    fun findContentFragment(classLoader: ClassLoader, activity: Activity): Any? {
        val manager = ScReflect.call(activity, listOf("getSupportFragmentManager")) ?: return null
        val fragmentClass = classLoader.findClassOrNull(CLASS_FRAGMENT)
        val findMethod = manager.javaClass.methods.firstOrNull { method ->
            method.parameterCount == 1 &&
                method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                (fragmentClass == null || method.returnType == fragmentClass)
        } ?: return null
        return try {
            findMethod.invoke(manager, android.R.id.content)
        } catch (_: Throwable) {
            null
        }
    }

    /** 在 Fragment 或 PreferenceGroup 中按 key 查找 Preference（兼容混淆名 `h`）。 */
    fun findPreference(owner: Any?, key: CharSequence): Any? =
        ScReflect.call(owner, listOf("findPreference"), key)
            ?: ScReflect.call(owner, listOf("h"), key)

    /** 向 PreferenceGroup 添加 Preference（兼容混淆名 `g`）。 */
    fun addPreference(group: Any?, preference: Any?): Boolean {
        if (group == null || preference == null) return false
        val method = ScReflect.findInstanceMethod(
            group.javaClass,
            listOf("addPreference", "g"),
            arrayOf<Any?>(preference),
        ) ?: return false
        return try {
            method.invoke(group, preference)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 创建与原生风格一致的 `miuix.preference.TextPreference`，失败时降级为标准 Preference。 */
    fun createTextPreference(classLoader: ClassLoader, context: Context): Any? {
        for (className in arrayOf(CLASS_TEXT_PREFERENCE, CLASS_PREFERENCE)) {
            val clazz = classLoader.findClassOrNull(className) ?: continue
            try {
                return clazz.getConstructor(Context::class.java).newInstance(context)
            } catch (_: Throwable) {
                // 尝试下一个候选
            }
        }
        return null
    }

    /**
     * 将 Preference 移动至分组内的指定索引。
     *
     * androidx PreferenceAdapter 重建时会依据 `Preference.order` 重新排序，
     * 因此必须同步为分组内全部兄弟行重新分配单调递增的 order，再刷新层级。
     */
    @Suppress("UNCHECKED_CAST")
    fun movePreferenceToIndex(
        module: XposedModule,
        group: Any?,
        preference: Any?,
        targetIndex: Int,
    ): Boolean {
        if (group == null || preference == null || targetIndex < 0) {
            module.log(Log.WARN, TAG, "movePreferenceToIndex: invalid args (group=${group?.javaClass?.name})")
            return false
        }
        val internalList = ScReflect.firstFieldValue(group) { _, value ->
            value is List<*> && value.any { it === preference }
        } as? MutableList<Any?>
        if (internalList == null) {
            module.log(
                Log.WARN,
                TAG,
                "movePreferenceToIndex: internal preference list not found on ${group.javaClass.name}",
            )
            return false
        }
        val currentIndex = internalList.indexOfFirst { it === preference }
        if (currentIndex < 0) {
            module.log(Log.WARN, TAG, "movePreferenceToIndex: target preference not in internal list")
            return false
        }

        val desired = ArrayList<Any?>(internalList.size)
        internalList.forEach { if (it !== preference) desired.add(it) }
        val insertAt = targetIndex.coerceAtMost(desired.size)
        desired.add(insertAt, preference)

        var orderFailures = 0
        desired.forEachIndexed { index, item ->
            if (!setPreferenceOrder(item, index)) orderFailures++
        }
        if (orderFailures > 0) {
            module.log(
                Log.WARN,
                TAG,
                "movePreferenceToIndex: setOrder failed on $orderFailures/${desired.size} preferences",
            )
        }

        try {
            internalList.clear()
            internalList.addAll(desired)
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "movePreferenceToIndex: mutate internal list failed", t)
        }
        notifyPreferenceHierarchyChanged(group)

        if (currentIndex != insertAt) {
            module.log(
                Log.INFO,
                TAG,
                "moved preference to index $insertAt (was $currentIndex), order=" +
                    desired.map { preferenceKeyOf(it) },
            )
        }
        return orderFailures == 0
    }

    private fun setPreferenceOrder(preference: Any?, order: Int): Boolean {
        val target = preference ?: return false
        val method = ScReflect.findInstanceMethod(
            target.javaClass,
            listOf("setOrder"),
            arrayOf<Any?>(order),
        ) ?: return false
        return try {
            method.invoke(target, order)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun preferenceKeyOf(preference: Any?): String? =
        ScReflect.call(preference, listOf("getKey")) as? String

    fun notifyPreferenceHierarchyChanged(target: Any?) {
        ScReflect.call(target, listOf("notifyHierarchyChanged"))
        ScReflect.call(target, listOf("notifyChanged"))
    }

    fun isPreferenceFragment(clazz: Class<*>): Boolean {
        var current: Class<*>? = clazz
        while (current != null) {
            if (PREFERENCE_FRAGMENT_BASES.contains(current.name)) return true
            current = current.superclass
        }
        return false
    }

    fun localized(zh: String, en: String): String =
        if (Locale.getDefault().language.startsWith("zh")) zh else en

    private val FUNCTION_TITLE_FALLBACK = mapOf(
        FUNCTION_NONE to "无操作",
        FUNCTION_TURN_ON_TORCH to "手电筒",
        "launch_camera" to "相机",
        "mi_pay" to "小米钱包",
        "launch_smarthome" to "小米一指连",
    )

    @Suppress("DEPRECATION")
    fun functionTitle(context: Context, rawFunction: String?): String {
        val function = rawFunction?.trim().orEmpty()
        val normalized = if (function.isEmpty()) FUNCTION_NONE else function
        val resourceNames = when (normalized) {
            FUNCTION_NONE -> listOf("key_none")
            "mi_pay" -> if (hasNfc(context)) {
                listOf("mi_pay_summary", "mi_pay")
            } else {
                listOf("mi_pay_summary_without_nfc", "mi_pay")
            }
            else -> listOf(normalized)
        }
        val resources = context.resources
        for (resourceName in resourceNames) {
            val resourceId = try {
                resources.getIdentifier(resourceName, "string", PKG_SECURITYCORE)
            } catch (_: Throwable) {
                0
            }
            if (resourceId != 0) {
                val title = try {
                    resources.getString(resourceId)
                } catch (_: Throwable) {
                    null
                }
                if (!title.isNullOrEmpty()) return title
            }
        }
        return FUNCTION_TITLE_FALLBACK[normalized] ?: normalized
    }

    private fun hasNfc(context: Context): Boolean = try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)
    } catch (_: Throwable) {
        false
    }

    fun isInternationalBuild(classLoader: ClassLoader): Boolean = try {
        val buildClass = classLoader.findClassOrNull("miui.os.Build")
        buildClass?.getField("IS_INTERNATIONAL_BUILD")?.getBoolean(null) ?: false
    } catch (_: Throwable) {
        false
    }

    fun readSystemString(classLoader: ClassLoader, context: Context, key: String): String? {
        val resolver = context.contentResolver
        val miuiSystem = classLoader.findClassOrNull("android.provider.MiuiSettings\$System")
        if (miuiSystem != null) {
            val method = ScReflect.findStaticMethod(
                miuiSystem,
                listOf("getStringForUser"),
                arrayOf<Any?>(resolver, key, -2),
            )
            if (method != null) {
                val value = try {
                    method.invoke(null, resolver, key, -2)
                } catch (_: Throwable) {
                    null
                }
                if (value is String) return value
            }
        }
        val aospSystem = classLoader.findClassOrNull("android.provider.Settings\$System")
        if (aospSystem != null) {
            val method = ScReflect.findStaticMethod(
                aospSystem,
                listOf("getStringForUser"),
                arrayOf<Any?>(resolver, key, -2),
            )
            if (method != null) {
                val value = try {
                    method.invoke(null, resolver, key, -2)
                } catch (_: Throwable) {
                    null
                }
                if (value is String) return value
            }
        }
        return try {
            Settings.System.getString(resolver, key)
        } catch (_: Throwable) {
            null
        }
    }

    fun writeSystemString(classLoader: ClassLoader, context: Context, key: String, value: String): Boolean {
        val resolver = context.contentResolver
        val miuiSystem = classLoader.findClassOrNull("android.provider.MiuiSettings\$System")
        if (miuiSystem != null) {
            val method = ScReflect.findStaticMethod(
                miuiSystem,
                listOf("putStringForUser"),
                arrayOf<Any?>(resolver, key, value, -2),
            )
            if (method != null) {
                try {
                    method.invoke(null, resolver, key, value, -2)
                    return true
                } catch (_: Throwable) {
                    // 降级尝试 AOSP 接口
                }
            }
        }
        val aospSystem = classLoader.findClassOrNull("android.provider.Settings\$System")
        if (aospSystem != null) {
            val method = ScReflect.findStaticMethod(
                aospSystem,
                listOf("putStringForUser"),
                arrayOf<Any?>(resolver, key, value, -2),
            )
            if (method != null) {
                try {
                    method.invoke(null, resolver, key, value, -2)
                    return true
                } catch (_: Throwable) {
                    // 降级尝试公开 API
                }
            }
        }
        return try {
            Settings.System.putString(resolver, key, value)
        } catch (_: Throwable) {
            false
        }
    }
}
