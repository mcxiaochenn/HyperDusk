package com.mcxiaochen.hyperdusk.hook.home

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 系统桌面 Native 探针桥接（ABI v2）。
 *
 * 提供只读的动态库运行时探测、FRB 导出符号解析掩码与 `frb_get_rust_content_hash()` 版本指纹读取；
 * 加载或解析失败时返回安全默认值，不抛出异常。
 */
internal object HomeNativeBridge {

    private const val LIB_NAME = "hyperdusk_home_probe"

    const val RUNTIME_FLAG_APP_LAUNCHER = 1 shl 0
    const val RUNTIME_FLAG_FLUTTER_APP = 1 shl 1
    const val RUNTIME_FLAG_HYPEROS_FLUTTER = 1 shl 2

    const val FRB_FLAG_HASH = 1 shl 0
    const val FRB_FLAG_DISPATCHER_PRIMARY = 1 shl 1
    const val FRB_FLAG_DISPATCHER_SYNC = 1 shl 2
    const val FRB_FLAGS_ALL = FRB_FLAG_HASH or FRB_FLAG_DISPATCHER_PRIMARY or FRB_FLAG_DISPATCHER_SYNC

    private val loadAttempted = AtomicBoolean(false)

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var lastLoadError: String? = null
        private set

    fun ensureLoaded(): Boolean {
        if (isLoaded) return true
        if (!loadAttempted.compareAndSet(false, true)) return isLoaded
        return try {
            System.loadLibrary(LIB_NAME)
            isLoaded = true
            lastLoadError = null
            true
        } catch (t: Throwable) {
            isLoaded = false
            lastLoadError = t.javaClass.simpleName + ": " + (t.message ?: "unknown")
            false
        }
    }

    fun getAbiVersionOrZero(): Int {
        if (!ensureLoaded()) return 0
        return runCatching { nativeGetProbeAbiVersion() }.getOrDefault(0)
    }

    fun probeHomeRuntimeFlags(): Int {
        if (!ensureLoaded()) return 0
        return runCatching { nativeProbeHomeRuntime() }.getOrDefault(0)
    }

    fun probeFrbSymbolFlags(): Int {
        if (!ensureLoaded()) return 0
        return runCatching { nativeProbeFrbSymbols() }.getOrDefault(0)
    }

    fun readFrbContentHash(): Int {
        if (!ensureLoaded()) return 0
        return runCatching { nativeReadFrbContentHash() }.getOrDefault(0)
    }

    @JvmStatic
    private external fun nativeGetProbeAbiVersion(): Int

    @JvmStatic
    private external fun nativeProbeHomeRuntime(): Int

    @JvmStatic
    private external fun nativeProbeFrbSymbols(): Int

    @JvmStatic
    private external fun nativeReadFrbContentHash(): Int
}
