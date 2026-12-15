package com.mcxiaochen.hyperdusk.hook.home

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 系统桌面 Native 探针桥接（Phase 1 底座）。
 *
 * Phase 1 仅验证 `libhyperdusk_home_probe.so` 的 NDK 编译、APK 打包、安全加载与只读运行时探测；
 * Phase 2 将在此基础上扩展 FRB 状态旁路监听与安全降级逻辑。
 */
internal object HomeNativeBridge {

    private const val LIB_NAME = "hyperdusk_home_probe"

    const val RUNTIME_FLAG_APP_LAUNCHER = 1 shl 0
    const val RUNTIME_FLAG_FLUTTER_APP = 1 shl 1
    const val RUNTIME_FLAG_HYPEROS_FLUTTER = 1 shl 2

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

    @JvmStatic
    private external fun nativeGetProbeAbiVersion(): Int

    @JvmStatic
    private external fun nativeProbeHomeRuntime(): Int
}
