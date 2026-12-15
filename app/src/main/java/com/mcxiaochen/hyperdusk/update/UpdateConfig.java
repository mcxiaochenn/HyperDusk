/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.update;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 更新通道（稳定版 / 预览版 Beta / 开发版 CI）与更新渠道（中国大陆 / 全球）的配置与首启自动识别。
 */
public final class UpdateConfig {

    public static final String CHANNEL_STABLE = "stable";
    public static final String CHANNEL_BETA = "beta";
    public static final String CHANNEL_CI = "ci";

    public static final String MIRROR_CN = "cn";
    public static final String MIRROR_GLOBAL = "global";

    private static final Pattern CN_SYSTEM_PATTERN = Pattern.compile(
        "(?i)(^|[^a-z])cn([^a-z]|$)|cnxm|china|zh[-_]cn"
    );

    private UpdateConfig() {
    }

    /**
     * 仅在未写入过对应偏好时执行首启初始化；用户后续手动更改将永久保留。
     */
    public static void ensureInitialized(@NonNull Context context) {
        if (!PrefsBridge.contains(HyperDuskKeys.PREF_UPDATE_CHANNEL)) {
            PrefsBridge.putString(HyperDuskKeys.PREF_UPDATE_CHANNEL, getDefaultChannel());
        }
        if (!PrefsBridge.contains(HyperDuskKeys.PREF_UPDATE_MIRROR)) {
            PrefsBridge.putString(HyperDuskKeys.PREF_UPDATE_MIRROR, detectDefaultMirror(context));
        }
    }

    @NonNull
    public static String normalizeChannel(String raw) {
        if (CHANNEL_STABLE.equalsIgnoreCase(raw)) {
            return CHANNEL_STABLE;
        }
        if (CHANNEL_BETA.equalsIgnoreCase(raw)) {
            return CHANNEL_BETA;
        }
        return CHANNEL_CI;
    }

    @NonNull
    public static String getDefaultChannel() {
        return normalizeChannel(BuildConfig.UPDATE_CHANNEL);
    }

    @NonNull
    public static String getChannel() {
        String value = PrefsBridge.getString(HyperDuskKeys.PREF_UPDATE_CHANNEL, getDefaultChannel());
        return normalizeChannel(value);
    }

    @NonNull
    public static String getMirror(@NonNull Context context) {
        ensureInitialized(context);
        String value = PrefsBridge.getString(HyperDuskKeys.PREF_UPDATE_MIRROR, MIRROR_GLOBAL);
        return MIRROR_CN.equals(value) ? MIRROR_CN : MIRROR_GLOBAL;
    }

    @NonNull
    public static String getChannelLabel(@NonNull String channel) {
        if (CHANNEL_STABLE.equals(channel)) return "稳定版";
        if (CHANNEL_BETA.equals(channel)) return "预览版（Beta）";
        return "开发版（CI）";
    }

    @NonNull
    public static String getChannelShortLabel(@NonNull String channel) {
        if (CHANNEL_STABLE.equals(channel)) return "稳定版";
        if (CHANNEL_BETA.equals(channel)) return "预览版";
        return "开发版";
    }

    @NonNull
    public static String getMirrorLabel(@NonNull String mirror) {
        return MIRROR_CN.equals(mirror) ? "中国大陆" : "全球";
    }

    @NonNull
    public static String getChannelSummary(@NonNull String channel) {
        if (CHANNEL_STABLE.equals(channel)) {
            return "稳定版（仅从正式 Release 拉取稳定发布包）";
        }
        if (CHANNEL_BETA.equals(channel)) {
            return "预览版（优先 Pre-Release 公测包，遇更新正式版自动毕业，隔离 CI）";
        }
        return "开发版（从主干 CI 构建拉取最新测试包）";
    }

    @NonNull
    public static String getMirrorSummary(@NonNull String mirror) {
        return MIRROR_CN.equals(mirror)
            ? "中国大陆（" + trimTrailingSlash(BuildConfig.CN_UPDATE_BASE_URL) + " · EdgeOne）"
            : "全球（GitHub 官方源直连）";
    }

    @NonNull
    public static String getCnBaseUrl() {
        return trimTrailingSlash(BuildConfig.CN_UPDATE_BASE_URL);
    }

    @NonNull
    public static String getGlobalPagesRawBaseUrl() {
        return trimTrailingSlash(BuildConfig.GLOBAL_PAGES_RAW_BASE_URL);
    }

    @NonNull
    public static String getGithubLatestReleaseApiUrl() {
        return "https://api.github.com/repos/" + BuildConfig.GITHUB_REPO + "/releases/latest";
    }

    @NonNull
    public static String getGithubReleasesListApiUrl() {
        return "https://api.github.com/repos/" + BuildConfig.GITHUB_REPO + "/releases?per_page=20";
    }

    @NonNull
    public static String getGithubReleasesWebUrl() {
        return "https://github.com/" + BuildConfig.GITHUB_REPO + "/releases";
    }

    static String detectDefaultMirror(@NonNull Context context) {
        String[] signals = new String[]{
            getSystemProperty("ro.miui.region"),
            getSystemProperty("ro.product.locale.region"),
            getSystemProperty("ro.product.locale"),
            getSystemProperty("persist.sys.locale"),
            getSystemProperty("ro.mi.os.version.incremental"),
            getSystemProperty("ro.build.display.id"),
            getSystemProperty("ro.product.mod_device"),
            Build.DISPLAY,
            getLocaleString(context)
        };
        for (String signal : signals) {
            if (!TextUtils.isEmpty(signal) && CN_SYSTEM_PATTERN.matcher(signal).find()) {
                return MIRROR_CN;
            }
        }
        return MIRROR_GLOBAL;
    }

    private static String getLocaleString(@NonNull Context context) {
        Locale locale = context.getResources().getConfiguration().getLocales().isEmpty()
            ? Locale.getDefault()
            : context.getResources().getConfiguration().getLocales().get(0);
        return locale.toLanguageTag() + " " + locale.getCountry() + " " + locale;
    }

    @SuppressLint("PrivateApi")
    private static String getSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object val = get.invoke(null, key, "");
            return val instanceof String ? (String) val : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    @NonNull
    private static String trimTrailingSlash(String url) {
        if (url == null) return "";
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }
}
