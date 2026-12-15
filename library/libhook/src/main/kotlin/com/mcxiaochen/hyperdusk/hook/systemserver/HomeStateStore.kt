package com.mcxiaochen.hyperdusk.hook.systemserver

import com.mcxiaochen.hyperdusk.config.HomeRuntimeState
import java.util.concurrent.atomic.AtomicReference

/**
 * `system_server` 侧无锁桌面运行态存储。
 *
 * 由 [HomeStateTracker] 更新，供 Phase 3 边缘手势拦截器与 Phase 4 浮层直接读取。
 */
internal object HomeStateStore {

    private val stateRef = AtomicReference(HomeRuntimeState.EMPTY)

    fun snapshot(): HomeRuntimeState = stateRef.get()

    fun updateWallpaperPosition(screenIndex: Int, screenCount: Int, nowMs: Long): HomeRuntimeState =
        stateRef.updateAndGet { current ->
            current.withWallpaperPosition(screenIndex, screenCount, nowMs)
        }

    fun updateWallpaperZoom(zoom: Float, nowMs: Long): HomeRuntimeState =
        stateRef.updateAndGet { current ->
            current.withWallpaperZoom(zoom, nowMs)
        }

    fun updateOpenFolder(folderId: Long, nowMs: Long): HomeRuntimeState =
        stateRef.updateAndGet { current ->
            current.withOpenFolder(folderId, nowMs)
        }
}
