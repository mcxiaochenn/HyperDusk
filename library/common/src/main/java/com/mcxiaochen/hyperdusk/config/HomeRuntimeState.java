/*
 * This file is part of HyperDusk.
 *
 * HyperDusk is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * Copyright (C) 2026 HyperDusk Contributors
 */
package com.mcxiaochen.hyperdusk.config;

/**
 * 桌面实时运行态不可变快照（跨模块状态契约）。
 *
 * 由 {@code system_server} 壁纸/窗口跟踪器与 {@code com.miui.home} Native 探针共同维护，
 * 供边缘手势拦截器与收敛浮层无锁读取。
 */
public final class HomeRuntimeState {

    public static final int MODE_UNKNOWN = -1;
    public static final int MODE_IDLE_HOME = 0;
    public static final int MODE_FOLDER_OPEN = 1;
    public static final int MODE_BLOCKED = 2;

    public static final int PROBE_DISABLED = 0;
    public static final int PROBE_WALLPAPER_ONLY = 1;
    public static final int PROBE_NATIVE_READY = 2;
    public static final int PROBE_DEGRADED = 3;

    public static final HomeRuntimeState EMPTY = new HomeRuntimeState(
        0,
        1,
        -1L,
        MODE_UNKNOWN,
        PROBE_DISABLED,
        0f,
        0,
        0L
    );

    public final int currentScreenIndex;
    public final int screenCount;
    public final long openFolderId;
    public final int launcherStateMode;
    public final int probeMode;
    public final float wallpaperZoom;
    public final int frbContentHash;
    public final long updatedAtMs;

    public HomeRuntimeState(
        int currentScreenIndex,
        int screenCount,
        long openFolderId,
        int launcherStateMode,
        int probeMode,
        float wallpaperZoom,
        int frbContentHash,
        long updatedAtMs
    ) {
        this.currentScreenIndex = currentScreenIndex;
        this.screenCount = Math.max(1, screenCount);
        this.openFolderId = openFolderId;
        this.launcherStateMode = launcherStateMode;
        this.probeMode = probeMode;
        this.wallpaperZoom = wallpaperZoom;
        this.frbContentHash = frbContentHash;
        this.updatedAtMs = updatedAtMs;
    }

    public HomeRuntimeState withWallpaperPosition(int newScreenIndex, int newScreenCount, long nowMs) {
        int safeCount = Math.max(1, newScreenCount);
        int safeIndex = Math.max(0, Math.min(newScreenIndex, safeCount - 1));
        int nextProbe = probeMode == PROBE_DISABLED ? PROBE_WALLPAPER_ONLY : probeMode;
        int nextMode = launcherStateMode == MODE_UNKNOWN ? MODE_IDLE_HOME : launcherStateMode;
        return new HomeRuntimeState(
            safeIndex,
            safeCount,
            openFolderId,
            nextMode,
            nextProbe,
            wallpaperZoom,
            frbContentHash,
            nowMs
        );
    }

    public HomeRuntimeState withWallpaperZoom(float newZoom, long nowMs) {
        int nextProbe = probeMode == PROBE_DISABLED ? PROBE_WALLPAPER_ONLY : probeMode;
        return new HomeRuntimeState(
            currentScreenIndex,
            screenCount,
            openFolderId,
            launcherStateMode,
            nextProbe,
            newZoom,
            frbContentHash,
            nowMs
        );
    }

    public HomeRuntimeState withOpenFolder(long newFolderId, long nowMs) {
        int nextMode = newFolderId > 0L ? MODE_FOLDER_OPEN : MODE_IDLE_HOME;
        return new HomeRuntimeState(
            currentScreenIndex,
            screenCount,
            newFolderId,
            nextMode,
            probeMode,
            wallpaperZoom,
            frbContentHash,
            nowMs
        );
    }

    public HomeRuntimeState withProbeInfo(int newProbeMode, int newFrbContentHash, long nowMs) {
        return new HomeRuntimeState(
            currentScreenIndex,
            screenCount,
            openFolderId,
            launcherStateMode,
            newProbeMode,
            wallpaperZoom,
            newFrbContentHash,
            nowMs
        );
    }

    public boolean isZoomedOut() {
        return wallpaperZoom > 0.05f;
    }

    public String summaryLine() {
        return "screen=" + (currentScreenIndex + 1) + "/" + screenCount
            + ", folder=" + openFolderId
            + ", mode=" + launcherStateMode
            + ", probe=" + probeMode
            + ", zoom=" + wallpaperZoom;
    }
}
