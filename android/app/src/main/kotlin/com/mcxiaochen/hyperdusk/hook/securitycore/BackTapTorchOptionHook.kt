package com.mcxiaochen.hyperdusk.hook.securitycore

import android.content.Context
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 为系统设置「背部轻敲」页（轻敲两下 / 轻敲三下）补充「手电筒 (`turn_on_torch`)」选项。
 *
 * 通过结构守卫定位 `MiShortcutFeatureUtil`（真实类名 `f2.t`），在其选项映射方法返回
 * `LinkedHashMap<功能值, 标题>` 后动态插入 `turn_on_torch`（紧跟 `screen_shot` 之后）。
 */
internal object BackTapTorchOptionHook {

    private const val TAG = HyperDuskKeys.TAG
    private const val HOOK_ID = "securitycore:MiShortcutFeatureUtil#getFunctionAndValuesMap"

    private val loggedInjected = AtomicBoolean(false)

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val utilClass = resolveShortcutUtilClass(classLoader)
        if (utilClass == null) {
            module.log(
                Log.WARN,
                TAG,
                "back tap torch option skipped: none of " +
                    "${SecurityCoreHooks.CANDIDATE_SHORTCUT_UTIL_CLASSES} found or structural guard failed",
            )
            return
        }
        val method = findFunctionMapMethod(utilClass)
        if (method == null) {
            module.log(
                Log.WARN,
                TAG,
                "back tap torch option skipped: e(String[], int) not found on ${utilClass.name}",
            )
            return
        }
        module.hookMethod(HOOK_ID, method) { chain ->
            val result = chain.proceed()
            try {
                if (isBackTapQuery(chain.getArg(0)) &&
                    HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_BACK_TAP_TORCH)
                ) {
                    augmentTorchOption(module, chain.getThisObject(), result) ?: result
                } else {
                    result
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "back tap torch option injection failed", t)
                result
            }
        }
        module.log(Log.INFO, TAG, "back tap torch option hook installed on ${utilClass.name}")
    }

    private fun isBackTapQuery(query: Any?): Boolean {
        val array = query as? Array<*> ?: return false
        return array.any {
            it == SecurityCoreHooks.PREF_KEY_BACK_DOUBLE_TAP || it == SecurityCoreHooks.PREF_KEY_BACK_TRIPLE_TAP
        }
    }

    private fun augmentTorchOption(module: XposedModule, utilInstance: Any?, result: Any?): Any? {
        val map = result as? LinkedHashMap<*, *> ?: return null
        if (map.containsKey(SecurityCoreHooks.FUNCTION_TURN_ON_TORCH)) return null
        val title = resolveTorchTitle(utilInstance)
        val merged = LinkedHashMap<Any?, Any?>(map.size + 1)
        var inserted = false
        for ((key, value) in map) {
            merged[key] = value
            if (!inserted && key == SecurityCoreHooks.FUNCTION_SCREEN_SHOT) {
                merged[SecurityCoreHooks.FUNCTION_TURN_ON_TORCH] = title
                inserted = true
            }
        }
        if (!inserted) {
            merged[SecurityCoreHooks.FUNCTION_TURN_ON_TORCH] = title
        }
        if (loggedInjected.compareAndSet(false, true)) {
            module.log(
                Log.INFO,
                TAG,
                "back tap list augmented: inserted ${SecurityCoreHooks.FUNCTION_TURN_ON_TORCH} " +
                    "(title=\"$title\", after=${SecurityCoreHooks.FUNCTION_SCREEN_SHOT})",
            )
        }
        return merged
    }

    private fun resolveTorchTitle(utilInstance: Any?): String {
        val context = findContext(utilInstance)
        if (context != null) {
            try {
                val resources = context.resources
                val id = resources.getIdentifier(
                    SecurityCoreHooks.FUNCTION_TURN_ON_TORCH,
                    "string",
                    context.packageName,
                )
                if (id != 0) return resources.getString(id)
            } catch (_: Throwable) {
                // 降级使用硬编码文案
            }
        }
        return SecurityCoreHooks.localized("手电筒", "Flashlight")
    }

    private fun findContext(utilInstance: Any?): Context? {
        if (utilInstance == null) return null
        val known = ScReflect.fieldValue(utilInstance, "f7069a") as? Context
        if (known != null) return known
        return ScReflect.firstFieldValue(utilInstance) { _, value -> value is Context } as? Context
    }

    private fun resolveShortcutUtilClass(classLoader: ClassLoader): Class<*>? {
        for (className in SecurityCoreHooks.CANDIDATE_SHORTCUT_UTIL_CLASSES) {
            val clazz = classLoader.findClassOrNull(className) ?: continue
            if (passesStructuralGuards(clazz)) return clazz
        }
        return null
    }

    private fun passesStructuralGuards(clazz: Class<*>): Boolean {
        val hasFactory = clazz.declaredMethods.any { method ->
            Modifier.isStatic(method.modifiers) &&
                method.name == "f" &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == Context::class.java &&
                method.returnType == clazz
        }
        if (!hasFactory) return false
        if (findFunctionMapMethod(clazz) == null) return false
        return clazz.declaredFields.any { field ->
            !Modifier.isStatic(field.modifiers) &&
                (field.type == Context::class.java || field.type == Any::class.java)
        }
    }

    private fun findFunctionMapMethod(clazz: Class<*>): Method? {
        val byName = clazz.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.name == "e" &&
                matchesFunctionMapSignature(method)
        }
        if (byName != null) return byName
        return clazz.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) && matchesFunctionMapSignature(method)
        }
    }

    private fun matchesFunctionMapSignature(method: Method): Boolean =
        method.parameterCount == 2 &&
            method.parameterTypes[0] == Array<String>::class.java &&
            method.parameterTypes[1] == Int::class.javaPrimitiveType &&
            Map::class.java.isAssignableFrom(method.returnType)
}
