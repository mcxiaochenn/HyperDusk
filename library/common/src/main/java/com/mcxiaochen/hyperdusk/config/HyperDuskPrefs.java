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

import android.content.SharedPreferences;
import android.util.Log;

import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;

import io.github.libxposed.api.XposedModule;

/**
 * 被注入进程内的配置读取入口。
 *
 * 实际存储在 {@link PrefsBridge}：App 进程写本地并同步到 LSPosed remote，
 * Hook 进程通过 {@link #attach(XposedModule)} 拿到同一份 remote 只读视图。
 */
public final class HyperDuskPrefs {

    private static volatile boolean attached;

    /** 在模块加载阶段调用一次。 */
    public static void attach(XposedModule module) {
        if (attached) return;
        try {
            SharedPreferences remote = module.getRemotePreferences(HyperDuskKeys.PREFS_GROUP);
            PrefsBridge.initForHook(remote);
            attached = true;
        } catch (Throwable t) {
            module.log(Log.WARN, HyperDuskKeys.TAG, "remote preferences unavailable, fall back to defaults", t);
        }
    }

    public static boolean getBoolean(String key, boolean defaultValue) {
        try {
            return PrefsBridge.getBoolean(key, defaultValue);
        } catch (Throwable t) {
            return defaultValue;
        }
    }

    public static String getString(String key, String defaultValue) {
        try {
            return PrefsBridge.getString(key, defaultValue);
        } catch (Throwable t) {
            return defaultValue;
        }
    }

    /** 总开关状态，默认启用；框架不支持 remote 能力时降级为开启。 */
    public static boolean isModuleEnabled() {
        return getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true);
    }

    /** 判定子功能是否激活：必须总开关与子开关同时为 true；默认关闭集合中的开关未配置时返回 false。 */
    public static boolean isFeatureEnabled(String featureKey) {
        boolean defaultEnabled = !HyperDuskKeys.DEFAULT_OFF_FEATURE_KEYS.contains(featureKey);
        return isFeatureEnabled(featureKey, defaultEnabled);
    }

    /** 判定子功能是否激活（显式指定未配置时的默认值）。 */
    public static boolean isFeatureEnabled(String featureKey, boolean defaultValue) {
        return isModuleEnabled() && getBoolean(featureKey, defaultValue);
    }

    private HyperDuskPrefs() {
    }
}
