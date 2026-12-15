/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.update;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * 远程版本检查结果元数据。
 */
public final class UpdateInfo {

    public final String channel;
    public final String mirror;
    public final String versionName;
    public final int versionCode;
    public final String gitHash;
    public final String buildTime;
    public final String changelog;
    public final String downloadUrl;
    public final String fileName;
    public final String sha256;
    public final long sizeBytes;
    public final String releasePageUrl;
    public final boolean graduatedFromBeta;

    public UpdateInfo(
        @NonNull String channel,
        @NonNull String mirror,
        @NonNull String versionName,
        int versionCode,
        @NonNull String gitHash,
        @NonNull String buildTime,
        @NonNull String changelog,
        @NonNull String downloadUrl,
        @NonNull String fileName,
        @Nullable String sha256,
        long sizeBytes,
        @Nullable String releasePageUrl
    ) {
        this(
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
            releasePageUrl,
            false
        );
    }

    public UpdateInfo(
        @NonNull String channel,
        @NonNull String mirror,
        @NonNull String versionName,
        int versionCode,
        @NonNull String gitHash,
        @NonNull String buildTime,
        @NonNull String changelog,
        @NonNull String downloadUrl,
        @NonNull String fileName,
        @Nullable String sha256,
        long sizeBytes,
        @Nullable String releasePageUrl,
        boolean graduatedFromBeta
    ) {
        this.channel = channel;
        this.mirror = mirror;
        this.versionName = versionName;
        this.versionCode = versionCode;
        this.gitHash = gitHash;
        this.buildTime = buildTime;
        this.changelog = changelog;
        this.downloadUrl = downloadUrl;
        this.fileName = fileName;
        this.sha256 = sha256 == null ? "" : sha256.trim().toLowerCase(Locale.ROOT);
        this.sizeBytes = sizeBytes;
        this.releasePageUrl = releasePageUrl == null ? "" : releasePageUrl.trim();
        this.graduatedFromBeta = graduatedFromBeta;
    }

    @NonNull
    public UpdateInfo asGraduatedFromBeta() {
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
            releasePageUrl,
            true
        );
    }

    public boolean isChannelSwitch(@NonNull String localBuiltChannel) {
        return !TextUtils.isEmpty(localBuiltChannel) && !localBuiltChannel.equalsIgnoreCase(channel);
    }

    public boolean isDowngrade(int localVersionCode) {
        return versionCode > 0 && localVersionCode > 0 && versionCode < localVersionCode;
    }

    /**
     * 判断远端包是否需要向用户提示更新：
     * 1. 若用户切换了更新通道（例如当前为 ci，切换到了 beta / stable 且存在远端发布），允许提示切换。
     * 2. 否则按 versionCode -> semver -> gitHash 递进比对。
     */
    public boolean isUpdateAvailable(int localVersionCode,
                                     @NonNull String localVersionName,
                                     @NonNull String localGitHash,
                                     @NonNull String localBuiltChannel) {
        if (TextUtils.isEmpty(downloadUrl)) {
            return false;
        }
        boolean switchingChannel = isChannelSwitch(localBuiltChannel);
        if (switchingChannel) {
            if (versionCode > 0 && versionCode == localVersionCode
                && !TextUtils.isEmpty(gitHash) && gitHash.equalsIgnoreCase(localGitHash)) {
                return false;
            }
            return true;
        }
        if (versionCode > 0 && localVersionCode > 0) {
            if (versionCode != localVersionCode) {
                return versionCode > localVersionCode;
            }
            return !TextUtils.isEmpty(gitHash)
                && !"unknown".equalsIgnoreCase(gitHash)
                && !gitHash.equalsIgnoreCase(localGitHash);
        }
        int semverCmp = compareSemver(versionName, localVersionName);
        if (semverCmp != 0) {
            return semverCmp > 0;
        }
        return !TextUtils.isEmpty(gitHash)
            && !"unknown".equalsIgnoreCase(gitHash)
            && !gitHash.equalsIgnoreCase(localGitHash);
    }

    /**
     * 比较两个远端更新元数据的新旧程度（优先 versionCode，其次 SemVer 含预发布后缀）。
     */
    public static int compareRemote(@NonNull UpdateInfo a, @NonNull UpdateInfo b) {
        if (a.versionCode > 0 && b.versionCode > 0 && a.versionCode != b.versionCode) {
            return Integer.compare(a.versionCode, b.versionCode);
        }
        int semverCmp = compareSemver(a.versionName, b.versionName);
        if (semverCmp != 0) {
            return semverCmp;
        }
        return Integer.compare(a.versionCode, b.versionCode);
    }

    public static int compareSemver(@Nullable String remote, @Nullable String local) {
        int[] r = parseSemverParts(remote);
        int[] l = parseSemverParts(local);
        int len = Math.max(r.length, l.length);
        for (int i = 0; i < len; i++) {
            int rv = i < r.length ? r[i] : 0;
            int lv = i < l.length ? l[i] : 0;
            if (rv != lv) {
                return Integer.compare(rv, lv);
            }
        }
        String rPre = extractPreRelease(remote);
        String lPre = extractPreRelease(local);
        if (TextUtils.isEmpty(rPre) && TextUtils.isEmpty(lPre)) {
            return 0;
        }
        // 正式版 (无预发布后缀) > 预发布版 (如 0.2.0 > 0.2.0-beta.1)
        if (TextUtils.isEmpty(rPre)) return 1;
        if (TextUtils.isEmpty(lPre)) return -1;
        return comparePreReleaseIdentifiers(rPre, lPre);
    }

    private static String extractPreRelease(@Nullable String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        String cleaned = raw.trim();
        int dash = cleaned.indexOf('-');
        return dash >= 0 && dash + 1 < cleaned.length() ? cleaned.substring(dash + 1) : "";
    }

    private static int comparePreReleaseIdentifiers(@NonNull String a, @NonNull String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            if (i >= pa.length) return -1;
            if (i >= pb.length) return 1;
            String sa = pa[i];
            String sb = pb[i];
            Integer na = tryParseInt(sa);
            Integer nb = tryParseInt(sb);
            int cmp;
            if (na != null && nb != null) {
                cmp = Integer.compare(na, nb);
            } else {
                cmp = sa.compareToIgnoreCase(sb);
            }
            if (cmp != 0) return cmp;
        }
        return 0;
    }

    @Nullable
    private static Integer tryParseInt(@NonNull String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int[] parseSemverParts(@Nullable String raw) {
        if (TextUtils.isEmpty(raw)) return new int[0];
        String cleaned = raw.trim();
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1);
        }
        int dash = cleaned.indexOf('-');
        if (dash >= 0) cleaned = cleaned.substring(0, dash);
        String[] parts = cleaned.split("\\.");
        int[] nums = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                nums[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (NumberFormatException ignored) {
                nums[i] = 0;
            }
        }
        return nums;
    }

    @NonNull
    public String formatDisplayVersion() {
        String base = versionName.startsWith("v") || versionName.startsWith("V")
            ? versionName
            : "v" + versionName;
        if (versionCode > 0 && !TextUtils.isEmpty(gitHash)) {
            return base + " (#" + versionCode + " · " + gitHash + ")";
        }
        if (versionCode > 0) {
            return base + " (#" + versionCode + ")";
        }
        if (!TextUtils.isEmpty(gitHash)) {
            return base + " (" + gitHash + ")";
        }
        return base;
    }
}
