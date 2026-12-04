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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 将远端 APK 下载至 {@code cacheDir/updates/} 并执行 SHA-256 完整性校验。
 */
public final class UpdateDownloader {

    public interface Callback {
        void onProgress(long downloadedBytes, long totalBytes);

        void onSuccess(@NonNull File apkFile);

        void onCancelled();

        void onError(@NonNull String message);
    }

    public static final class DownloadHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);

        public void cancel() {
            cancelled.set(true);
        }

        public boolean isCancelled() {
            return cancelled.get();
        }
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hyperdusk-update-download");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private UpdateDownloader() {
    }

    @NonNull
    public static DownloadHandle download(@NonNull Context context,
                                          @NonNull UpdateInfo info,
                                          @NonNull Callback callback) {
        Context appContext = context.getApplicationContext();
        DownloadHandle handle = new DownloadHandle();
        EXECUTOR.execute(() -> runDownload(appContext, info, handle, callback));
        return handle;
    }

    private static void runDownload(@NonNull Context context,
                                    @NonNull UpdateInfo info,
                                    @NonNull DownloadHandle handle,
                                    @NonNull Callback callback) {
        File updatesDir = new File(context.getCacheDir(), "updates");
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            MAIN_HANDLER.post(() -> callback.onError("无法创建更新缓存目录"));
            return;
        }
        cleanupOldFiles(updatesDir);

        String safeName = info.fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (!safeName.endsWith(".apk")) {
            safeName = safeName + ".apk";
        }
        File partFile = new File(updatesDir, safeName + ".part");
        File targetFile = new File(updatesDir, safeName);
        if (partFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
        }

        HttpURLConnection conn = null;
        try {
            conn = UpdateChecker.openConnection(info.downloadUrl, false);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("下载失败（HTTP " + code + "）");
            }
            long totalBytes = conn.getContentLengthLong();
            if (totalBytes <= 0 && info.sizeBytes > 0) {
                totalBytes = info.sizeBytes;
            }
            long finalTotal = totalBytes;

            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(partFile)) {
                byte[] buffer = new byte[16 * 1024];
                long downloaded = 0L;
                long lastNotifyMs = 0L;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (handle.isCancelled()) {
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                        MAIN_HANDLER.post(callback::onCancelled);
                        return;
                    }
                    out.write(buffer, 0, read);
                    downloaded += read;
                    long now = System.currentTimeMillis();
                    if (now - lastNotifyMs >= 100L || (finalTotal > 0 && downloaded == finalTotal)) {
                        lastNotifyMs = now;
                        long progressBytes = downloaded;
                        MAIN_HANDLER.post(() -> callback.onProgress(progressBytes, finalTotal));
                    }
                }
                out.getFD().sync();
            }

            if (!TextUtils.isEmpty(info.sha256)) {
                String actualSha = computeSha256(partFile);
                if (!info.sha256.equalsIgnoreCase(actualSha)) {
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                    throw new IOException("安装包 SHA-256 校验失败，已自动清理损坏文件");
                }
            }

            if (targetFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                targetFile.delete();
            }
            if (!partFile.renameTo(targetFile)) {
                throw new IOException("保存安装包文件失败");
            }
            MAIN_HANDLER.post(() -> callback.onSuccess(targetFile));
        } catch (Throwable t) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
            if (handle.isCancelled()) {
                MAIN_HANDLER.post(callback::onCancelled);
            } else {
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                MAIN_HANDLER.post(() -> callback.onError("下载出错：" + msg));
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void cleanupOldFiles(@NonNull File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    @NonNull
    private static String computeSha256(@NonNull File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[16 * 1024];
            int read;
            while ((read = in.read(buf)) != -1) {
                digest.update(buf, 0, read);
            }
        }
        byte[] hash = digest.digest();
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }
}
