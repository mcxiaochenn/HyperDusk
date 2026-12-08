/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.utils;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;

import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;

/** 跳转系统设置页、主题商店与外部链接。 */
public final class AppIntents {

    private static final String SHORTCUT_ACTIVITY = "com.miui.miinput.gesture.GestureShortcutActivity";
    private static final String BACKTAP_ACTIVITY = "com.miui.miinput.gesture.backtap.BackTapSettingsActivity";
    private static final String THEMEMANAGER_MAIN_ACTIVITY = "com.android.thememanager.ThemeResourceTabActivity";
    private static final String THEMEMANAGER_PROXY_ACTIVITY = "com.android.thememanager.ThemeResourceProxyTabActivity";
    private static final String THEMEMANAGER_ACTION_VIEW_HOME = "com.miui.theme.action.VIEW_HOME";
    private static final String THEMEMANAGER_HOME_URI = "theme://zhuti.xiaomi.com/mainpage";

    private AppIntents() {
    }

    public static boolean openSettings(Context context, String target) {
        switch (target == null ? "" : target) {
            case "shortcut":
                return launch(context, component(HyperDuskKeys.PKG_SECURITYCORE, SHORTCUT_ACTIVITY))
                    || launch(context, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            case "backtap":
                return launch(context, component(HyperDuskKeys.PKG_SECURITYCORE, BACKTAP_ACTIVITY))
                    || launch(context, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            case "accessibility":
                return launch(context, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            case "bluetooth":
                return launch(context, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            case "thememanager":
                return openThemeManager(context);
            default:
                return false;
        }
    }

    public static boolean openUrl(Context context, String url) {
        if (url == null || url.trim().isEmpty()) return false;
        return launch(context, new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())));
    }

    private static boolean openThemeManager(Context context) {
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(HyperDuskKeys.PKG_THEMEMANAGER);
        if (intent != null && launch(context, intent)) return true;
        if (launch(context, new Intent(THEMEMANAGER_ACTION_VIEW_HOME).setPackage(HyperDuskKeys.PKG_THEMEMANAGER))) {
            return true;
        }
        if (launch(context, new Intent(Intent.ACTION_VIEW, Uri.parse(THEMEMANAGER_HOME_URI))
            .setPackage(HyperDuskKeys.PKG_THEMEMANAGER))) {
            return true;
        }
        if (launch(context, component(HyperDuskKeys.PKG_THEMEMANAGER, THEMEMANAGER_PROXY_ACTIVITY))) {
            return true;
        }
        return launch(context, component(HyperDuskKeys.PKG_THEMEMANAGER, THEMEMANAGER_MAIN_ACTIVITY));
    }

    private static Intent component(String pkg, String cls) {
        return new Intent().setComponent(new ComponentName(pkg, cls));
    }

    private static boolean launch(Context context, Intent intent) {
        try {
            context.startActivity(intent);
            return true;
        } catch (Throwable t) {
            Log.w(HyperDuskKeys.TAG, "startActivity failed: " + intent, t);
            return false;
        }
    }
}
