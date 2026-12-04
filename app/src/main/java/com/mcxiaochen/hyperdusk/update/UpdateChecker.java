/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.update;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.BuildConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 根据「更新渠道（中国大陆 / 全球）」与「更新通道（稳定版 / 开发版）」检查远端最新版本。
 *
 * 路由规则：
 * - 全球 + 稳定版：GitHub Releases API (latest)
 * - 全球 + 开发版：GitHub pages 分支 raw 文件 (raw.githubusercontent.com/.../pages/files/updates.json -> ci)
 * - 中国大陆 + 稳定版/开发版：https://hyperdusk.mcxiaochen.top/files/updates.json
 */
public final class UpdateChecker {

    public interface Callback {
        void onSuccess(@NonNull UpdateInfo info);

        void onError(@NonNull String message);
    }

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final Pattern VERSION_CODE_PATTERN = Pattern.compile("(?i)version\\s*code\\s*[:：=]\\s*(\\d+)");
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hyperdusk-update-check");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private UpdateChecker() {
    }

    public static void check(@NonNull Context context, @NonNull Callback callback) {
        Context appContext = context.getApplicationContext();
        String channel = UpdateConfig.getChannel();
        String mirror = UpdateConfig.getMirror(appContext);

        EXECUTOR.execute(() -> {
            try {
                UpdateInfo info;
                if (UpdateConfig.MIRROR_GLOBAL.equals(mirror) && UpdateConfig.CHANNEL_STABLE.equals(channel)) {
                    info = fetchFromGithubLatestRelease(mirror, channel);
                } else if (UpdateConfig.MIRROR_GLOBAL.equals(mirror)) {
                    String baseUrl = UpdateConfig.getGlobalPagesRawBaseUrl();
                    info = fetchFromPagesManifest(baseUrl, mirror, channel);
                } else {
                    String baseUrl = UpdateConfig.getCnBaseUrl();
                    info = fetchFromPagesManifest(baseUrl, mirror, channel);
                }
                MAIN_HANDLER.post(() -> callback.onSuccess(info));
            } catch (Throwable t) {
                String msg = formatErrorMessage(mirror, channel, t);
                MAIN_HANDLER.post(() -> callback.onError(msg));
            }
        });
    }

    @NonNull
    private static UpdateInfo fetchFromPagesManifest(@NonNull String baseUrl,
                                                     @NonNull String mirror,
                                                     @NonNull String channel) throws Exception {
        String manifestUrl = baseUrl + "/files/updates.json?t=" + (System.currentTimeMillis() / 60_000L);
        String body = httpGetText(manifestUrl, false);
        JSONObject root = new JSONObject(body);
        JSONObject channels = root.optJSONObject("channels");
        JSONObject entry = channels != null ? channels.optJSONObject(channel) : null;
        if (entry == null) {
            if (UpdateConfig.CHANNEL_STABLE.equals(channel)) {
                throw new IOException("当前渠道暂未索引到稳定版安装包，请先发布新 Release 或切换为「开发版 / 全球」");
            }
            throw new IOException("当前渠道暂未索引到开发版构建，请等待 CI 构建完成");
        }

        String rawUrl = entry.optString("downloadUrl", "");
        String downloadUrl = resolveUrl(baseUrl, rawUrl);
        if (TextUtils.isEmpty(downloadUrl)) {
            throw new IOException("更新清单缺少有效的下载地址");
        }

        String fileName = entry.optString("fileName", "");
        if (TextUtils.isEmpty(fileName)) {
            fileName = extractFileName(downloadUrl, "HyperDusk-" + channel + ".apk");
        }

        String versionName = entry.optString("versionName", "0.0.0");
        int versionCode = entry.optInt("versionCode", 0);
        String gitHash = entry.optString("gitHash", "");
        String buildTime = entry.optString("buildTime", "");
        String changelog = entry.optString("changelog", "");
        String sha256 = entry.optString("sha256", "");
        long sizeBytes = entry.optLong("sizeBytes", -1L);
        String releasePageUrl = entry.optString("releasePageUrl", UpdateConfig.getGithubReleasesWebUrl());

        return new UpdateInfo(
            channel,
            mirror,
            versionName,
            versionCode,
            gitHash,
            buildTime,
            changelog,
            downloadUrl,
            fileName,
            sha256,
            sizeBytes,
            releasePageUrl
        );
    }

    @NonNull
    private static UpdateInfo fetchFromGithubLatestRelease(@NonNull String mirror,
                                                           @NonNull String channel) throws Exception {
        String apiUrl = UpdateConfig.getGithubLatestReleaseApiUrl();
        String body = httpGetText(apiUrl, true);
        JSONObject release = new JSONObject(body);

        String tagName = release.optString("tag_name", "");
        String versionName = tagName.startsWith("v") || tagName.startsWith("V") ? tagName.substring(1) : tagName;
        if (TextUtils.isEmpty(versionName)) {
            versionName = release.optString("name", "0.0.0");
        }
        String releaseBody = release.optString("body", "");
        String publishedAt = release.optString("published_at", "");
        String htmlUrl = release.optString("html_url", UpdateConfig.getGithubReleasesWebUrl());

        JSONArray assets = release.optJSONArray("assets");
        JSONObject chosenApk = null;
        String checksumsUrl = null;
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                String url = asset.optString("browser_download_url", "");
                if (TextUtils.isEmpty(url)) continue;
                if (name.endsWith(".apk")) {
                    if (chosenApk == null || name.contains("-release")) {
                        chosenApk = asset;
                    }
                } else if ("SHA256SUMS".equalsIgnoreCase(name)) {
                    checksumsUrl = url;
                }
            }
        }
        if (chosenApk == null) {
            throw new IOException("最新 Release 未附带 APK 安装包");
        }

        String apkName = chosenApk.optString("name", "HyperDusk-release.apk");
        String downloadUrl = chosenApk.optString("browser_download_url", "");
        long sizeBytes = chosenApk.optLong("size", -1L);
        int versionCode = parseVersionCodeFromBody(releaseBody);
        String sha256 = resolveSha256FromChecksums(checksumsUrl, apkName);

        return new UpdateInfo(
            channel,
            mirror,
            versionName,
            versionCode,
            "",
            publishedAt,
            releaseBody,
            downloadUrl,
            apkName,
            sha256,
            sizeBytes,
            htmlUrl
        );
    }

    private static int parseVersionCodeFromBody(@Nullable String body) {
        if (TextUtils.isEmpty(body)) return 0;
        Matcher matcher = VERSION_CODE_PATTERN.matcher(body);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    @NonNull
    private static String resolveSha256FromChecksums(@Nullable String checksumsUrl, @NonNull String targetFile) {
        if (TextUtils.isEmpty(checksumsUrl)) return "";
        try {
            String text = httpGetText(checksumsUrl, false);
            for (String line : text.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                String[] parts = trimmed.split("\\s+");
                if (parts.length >= 2 && parts[0].length() == 64 && parts[parts.length - 1].endsWith(targetFile)) {
                    return parts[0].toLowerCase(Locale.ROOT);
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    @NonNull
    static String resolveUrl(@NonNull String baseUrl, @Nullable String rawUrl) {
        if (TextUtils.isEmpty(rawUrl)) return "";
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        String cleanRelative = trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
        return baseUrl + "/" + cleanRelative;
    }

    @NonNull
    private static String extractFileName(@NonNull String url, @NonNull String fallback) {
        int query = url.indexOf('?');
        String clean = query >= 0 ? url.substring(0, query) : url;
        int slash = clean.lastIndexOf('/');
        String name = slash >= 0 && slash + 1 < clean.length() ? clean.substring(slash + 1) : fallback;
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    @NonNull
    private static String httpGetText(@NonNull String urlString, boolean githubApi) throws IOException {
        HttpURLConnection conn = openConnection(urlString, githubApi);
        try {
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                throw new IOException("远端清单或发布尚未就绪（HTTP 404）");
            }
            if (code == HttpURLConnection.HTTP_FORBIDDEN || code == 429) {
                throw new IOException("请求过于频繁或被限流（HTTP " + code + "），可稍后重试或切换更新渠道");
            }
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " " + conn.getResponseMessage());
            }
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int len;
                while ((len = in.read(buf)) != -1) {
                    out.write(buf, 0, len);
                }
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            conn.disconnect();
        }
    }

    @NonNull
    static HttpURLConnection openConnection(@NonNull String urlString, boolean githubApi) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("User-Agent", "HyperDusk/" + BuildConfig.VERSION_NAME);
        if (githubApi) {
            conn.setRequestProperty("Accept", "application/vnd.github+json");
        }
        return conn;
    }

    @NonNull
    private static String formatErrorMessage(@NonNull String mirror,
                                             @NonNull String channel,
                                             @NonNull Throwable t) {
        String raw = t.getMessage();
        if (TextUtils.isEmpty(raw)) {
            raw = t.getClass().getSimpleName();
        }
        return "检查更新失败（" + UpdateConfig.getMirrorLabel(mirror)
            + " · " + UpdateConfig.getChannelLabel(channel) + "）：\n" + raw;
    }
}
