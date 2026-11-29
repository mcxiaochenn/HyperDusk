package com.mcxiaochen.hyperdusk.hook.core

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 面向混淆/内部类的通用反射调用工具。
 *
 * 支持按方法名候选列表、参数签名及父类链查找，并提供基于字段内容特征的定位能力。
 */
internal object ScReflect {

    fun call(target: Any?, names: List<String>, vararg args: Any?): Any? {
        val instance = target ?: return null
        val method = findInstanceMethod(instance.javaClass, names, args) ?: return null
        return method.invoke(instance, *args)
    }

    fun callStatic(clazz: Class<*>?, names: List<String>, vararg args: Any?): Any? {
        val target = clazz ?: return null
        val method = findStaticMethod(target, names, args) ?: return null
        return method.invoke(null, *args)
    }

    fun findInstanceMethod(clazz: Class<*>, names: List<String>, args: Array<out Any?>): Method? =
        findMethod(clazz, names, args, static = false)

    fun findStaticMethod(clazz: Class<*>, names: List<String>, args: Array<out Any?>): Method? =
        findMethod(clazz, names, args, static = true)

    private fun findMethod(
        clazz: Class<*>,
        names: List<String>,
        args: Array<out Any?>,
        static: Boolean,
    ): Method? {
        var current: Class<*>? = clazz
        while (current != null) {
            for (name in names) {
                val match = current.declaredMethods.firstOrNull { method ->
                    method.name == name &&
                        Modifier.isStatic(method.modifiers) == static &&
                        matches(method, args)
                }
                if (match != null) {
                    try {
                        match.isAccessible = true
                    } catch (_: Throwable) {
                        // 忽略不可修改可访问性的 public 方法
                    }
                    return match
                }
            }
            current = current.superclass
        }
        return null
    }

    private fun matches(method: Method, args: Array<out Any?>): Boolean {
        if (method.parameterCount != args.size) return false
        val types = method.parameterTypes
        for (index in args.indices) {
            if (!argumentMatches(types[index], args[index])) return false
        }
        return true
    }

    private fun argumentMatches(type: Class<*>, arg: Any?): Boolean = when {
        arg == null -> !type.isPrimitive
        type.isPrimitive -> when (type) {
            java.lang.Boolean.TYPE -> arg is Boolean
            java.lang.Integer.TYPE -> arg is Int
            java.lang.Long.TYPE -> arg is Long
            java.lang.Float.TYPE -> arg is Float
            java.lang.Double.TYPE -> arg is Double
            java.lang.Short.TYPE -> arg is Short
            java.lang.Byte.TYPE -> arg is Byte
            java.lang.Character.TYPE -> arg is Char
            else -> false
        }
        else -> type.isInstance(arg)
    }

    /** 沿继承链按字段名读取实例字段值。 */
    fun fieldValue(target: Any?, name: String): Any? {
        val instance = target ?: return null
        var current: Class<*>? = instance.javaClass
        while (current != null) {
            val field = try {
                current.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: Throwable) {
                null
            }
            if (field != null) {
                return try {
                    field.get(instance)
                } catch (_: Throwable) {
                    null
                }
            }
            current = current.superclass
        }
        return null
    }

    /** 按字段值特征查找第一个匹配的实例字段（用于字段名被混淆的场景）。 */
    fun firstFieldValue(target: Any?, predicate: (Field, Any?) -> Boolean): Any? {
        val instance = target ?: return null
        var current: Class<*>? = instance.javaClass
        while (current != null) {
            for (field in current.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                val value = try {
                    field.isAccessible = true
                    field.get(instance)
                } catch (_: Throwable) {
                    continue
                }
                if (predicate(field, value)) return value
            }
            current = current.superclass
        }
        return null
    }
}
