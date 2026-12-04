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

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;

import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.update.UpdateConfig;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 模块 App 进程入口：初始化本地偏好，并在绑定框架服务后把本地偏好同步到 RemotePreferences。
 */
public class Application extends fan.app.Application implements XposedServiceHelper.OnServiceListener {

    private static final String TAG = "HyperDusk";
    private static volatile XposedService sService;
    private static volatile String sBindError;
    private static final CopyOnWriteArrayList<Runnable> sStatusListeners = new CopyOnWriteArrayList<>();
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate() {
        super.onCreate();
        PrefsBridge.initForApp(this);
        UpdateConfig.ensureInitialized(this);
        try {
            XposedServiceHelper.registerListener(this);
            Log.i(TAG, "XposedServiceHelper listener registered");
        } catch (Throwable t) {
            sBindError = t.toString();
            Log.e(TAG, "register XposedService listener failed", t);
        }
    }

    public static void addStatusListener(Runnable listener) {
        if (listener != null) sStatusListeners.addIfAbsent(listener);
    }

    public static void removeStatusListener(Runnable listener) {
        sStatusListeners.remove(listener);
    }

    private static void notifyStatusChanged() {
        Runnable dispatch = () -> {
            for (Runnable listener : sStatusListeners) {
                try {
                    listener.run();
                } catch (Throwable ignored) {
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch.run();
        } else {
            sMainHandler.post(dispatch);
        }
    }

    @Override
    public void onServiceBind(XposedService service) {
        Log.i(TAG, "XposedService bound: " + service);
        sService = service;
        notifyStatusChanged();
        try {
            PrefsBridge.setRemotePrefs(service.getRemotePreferences(PrefsBridge.REMOTE_PREFS_GROUP));
        } catch (Throwable ignored) {
            // 读取远程偏好失败时保留本地值。
        }
    }

    @Override
    public void onServiceDied(XposedService service) {
        Log.w(TAG, "XposedService died: " + service);
        sService = null;
        PrefsBridge.setRemotePrefs(null);
        notifyStatusChanged();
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
        if (!isFrameworkConnected()) {
            return sBindError == null ? "未连接到 Xposed 框架" : ("未连接到 Xposed 框架（" + sBindError + "）");
        }
        String name = getFrameworkName();
        String version = getFrameworkVersion();
        int api = getApiVersion();
        StringBuilder sb = new StringBuilder(name == null ? "Xposed" : name);
        if (version != null && !version.isEmpty()) sb.append(' ').append(version);
        sb.append(" · API ").append(api < 0 ? "?" : api);
        return sb.toString();
    }
}
