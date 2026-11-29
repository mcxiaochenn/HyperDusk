/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.utils;

import android.content.Context;
import android.provider.Settings;

import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;

/** 「当前配置」展示用的系统值读取与动作名映射。 */
public final class ModuleInfo {

    private ModuleInfo() {
    }

    public static String getSystemSetting(Context context, String key, String fallback) {
        try {
            String value = Settings.System.getString(context.getContentResolver(), key);
            return value == null ? fallback : value;
        } catch (Throwable t) {
            return fallback;
        }
    }

    public static String volumeUpAction(Context context) {
        return actionLabel(getSystemSetting(context, HyperDuskKeys.SETTING_VOLUME_UP_DOUBLE_CLICK, ""));
    }

    public static String backDoubleTapAction(Context context) {
        return actionLabel(getSystemSetting(context, HyperDuskKeys.SETTING_BACK_DOUBLE_TAP, ""));
    }

    public static String backTripleTapAction(Context context) {
        return actionLabel(getSystemSetting(context, HyperDuskKeys.SETTING_BACK_TRIPLE_TAP, ""));
    }

    /** 系统手势 function 值 → 设置页展示的动作名；未知值原样返回。 */
    public static String actionLabel(String function) {
        if (function == null) return "未设置";
        String value = function.trim();
        if (value.isEmpty() || "none".equals(value)) return "未设置";
        switch (value) {
            case "turn_on_torch":
                return "手电筒";
            case "launch_camera":
                return "相机";
            case "launch_smarthome":
                return "小米一指连";
            case "mi_pay":
                return "公交·Mi Pay·门卡";
            case "au_pay":
                return "AU PAY";
            case "google_pay":
                return "Google Pay";
            case "screen_shot":
                return "截屏";
            case "launch_alipay_health_code":
                return "支付宝健康码";
            case "launch_ai_shortcut":
                return "AI 快捷功能";
            default:
                return value;
        }
    }
}
