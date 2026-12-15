package com.mcxiaochen.hyperdusk.hook.core

import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * 反射与 libxposed Hook 辅助工具。
 *
 * 所有类查找均使用目标进程的 ClassLoader 并抑制静态初始化；安装阶段异常统一降级记录，
 * 热路径 Hook 统一启用 [ExceptionMode.PROTECTIVE]。
 */
internal fun ClassLoader.findClassOrNull(className: String): Class<*>? = try {
    Class.forName(className, false, this)
} catch (_: Throwable) {
    null
}

/** 查找声明方法或继承的 public 方法，找不到返回 null。 */
internal fun Class<*>.findMethodOrNull(
    methodName: String,
    parameterTypes: Array<Class<*>> = emptyArray(),
): Method? {
    try {
        return getDeclaredMethod(methodName, *parameterTypes)
    } catch (_: Throwable) {
        // 继续尝试 public 继承方法
    }
    return try {
        getMethod(methodName, *parameterTypes)
    } catch (_: Throwable) {
        null
    }
}

/** 查找字段并解除访问限制。 */
internal fun Class<*>.findFieldOrNull(fieldName: String): Field? = try {
    getDeclaredField(fieldName).apply { isAccessible = true }
} catch (_: Throwable) {
    null
}

/** 安装带有保护模式的 Hook，返回句柄用于诊断。 */
internal fun XposedModule.hookMethod(
    hookId: String,
    method: Method,
    hooker: Hooker,
): HookHandle? = try {
    hook(method)
        .setId(hookId)
        .setExceptionMode(ExceptionMode.PROTECTIVE)
        .intercept(hooker)
        .also { log(Log.INFO, HyperDuskKeys.TAG, "hooked ${method.declaringClass.name}#${method.name} ($hookId)") }
} catch (t: Throwable) {
    log(Log.ERROR, HyperDuskKeys.TAG, "hook failed: $hookId", t)
    null
}

/** 安装带有保护模式的构造函数 Hook，返回句柄用于诊断。 */
internal fun XposedModule.hookConstructor(
    hookId: String,
    constructor: Constructor<*>,
    hooker: Hooker,
): HookHandle? = try {
    hook(constructor)
        .setId(hookId)
        .setExceptionMode(ExceptionMode.PROTECTIVE)
        .intercept(hooker)
        .also { log(Log.INFO, HyperDuskKeys.TAG, "hooked ${constructor.declaringClass.name}#<init> ($hookId)") }
} catch (t: Throwable) {
    log(Log.ERROR, HyperDuskKeys.TAG, "hook failed: $hookId", t)
    null
}

/** 对可能内联目标方法的调用方执行去优化，防止 Hook 回调被内联跳过。 */
internal fun XposedModule.tryDeoptimize(method: Method?, reason: String) {
    if (method == null) return
    try {
        val deoptimized = deoptimize(method)
        log(
            if (deoptimized) Log.INFO else Log.WARN,
            HyperDuskKeys.TAG,
            "deoptimize ${method.declaringClass.name}#${method.name} = $deoptimized ($reason)",
        )
    } catch (t: Throwable) {
        log(Log.WARN, HyperDuskKeys.TAG, "deoptimize failed: ${method.name} ($reason)", t)
    }
}
