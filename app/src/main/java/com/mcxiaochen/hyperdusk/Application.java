/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 */
package com.mcxiaochen.hyperdusk;

import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 模块 App 进程入口：初始化本地偏好，并在绑定框架服务后把本地偏好同步到 RemotePreferences。
 */
public class Application extends fan.app.Application implements XposedServiceHelper.OnServiceListener {

    private static volatile XposedService sService;

    @Override
    public void onCreate() {
        super.onCreate();
        PrefsBridge.initForApp(this);
        try {
            XposedServiceHelper.registerListener(this);
        } catch (Throwable ignored) {
            // 没有框架时静默降级为「未激活」。
        }
    }

    @Override
    public void onServiceBind(XposedService service) {
        sService = service;
        try {
            PrefsBridge.setRemotePrefs(service.getRemotePreferences(PrefsBridge.REMOTE_PREFS_GROUP));
        } catch (Throwable ignored) {
            // 读取远程偏好失败时保留本地值。
        }
    }

    @Override
    public void onServiceDied(XposedService service) {
        sService = null;
        PrefsBridge.setRemotePrefs(null);
    }

    public static boolean isFrameworkConnected() {
        return sService != null;
    }

    public static String getFrameworkName() {
        try {
            return sService == null ? null : sService.getFrameworkName();
        } catch (Throwable t) {
            return null;
        }
    }

    public static String getFrameworkVersion() {
        try {
            return sService == null ? null : sService.getFrameworkVersion();
        } catch (Throwable t) {
            return null;
        }
    }

    public static int getApiVersion() {
        try {
            return sService == null ? -1 : sService.getApiVersion();
        } catch (Throwable t) {
            return -1;
        }
    }

    public static String getFrameworkSummary() {
        if (!isFrameworkConnected()) return "未连接到 Xposed 框架";
        String name = getFrameworkName();
        String version = getFrameworkVersion();
        int api = getApiVersion();
        StringBuilder sb = new StringBuilder(name == null ? "Xposed" : name);
        if (version != null && !version.isEmpty()) sb.append(' ').append(version);
        sb.append(" · API ").append(api < 0 ? "?" : api);
        return sb.toString();
    }
}
