/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.utils.RootShell;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import fan.appcompat.app.AlertDialog;

/**
 * APK 安装器：优先尝试通过 Root 权限静默安装，失败或无 Root 时自动降级为系统包安装器。
 */
public final class UpdateInstaller {

    public interface InstallCallback {
        void onInstallingSilently();

        void onSilentInstallSuccess();

        void onFallbackToSystemInstaller(@NonNull String reason);

        void onFailed(@NonNull String reason);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hyperdusk-update-install");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private UpdateInstaller() {
    }

    public static void install(@NonNull Context context,
                               @NonNull File apkFile,
                               @NonNull InstallCallback callback) {
        Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            if (RootShell.hasRootAccess()) {
                MAIN_HANDLER.post(callback::onInstallingSilently);
                RootShell.Result result = RootShell.installApk(apkFile);
                if (result.ok) {
                    MAIN_HANDLER.post(callback::onSilentInstallSuccess);
                    return;
                }
                String reason = "Root 静默安装未成功（" + result.message + "），已切换为系统安装器";
                MAIN_HANDLER.post(() -> {
                    boolean launched = launchSystemInstaller(context, apkFile);
                    if (launched) {
                        callback.onFallbackToSystemInstaller(reason);
                    } else {
                        callback.onFailed(reason + "，且无法拉起系统安装界面");
                    }
                });
                return;
            }

            MAIN_HANDLER.post(() -> {
                boolean launched = launchSystemInstaller(context, apkFile);
                if (launched) {
                    callback.onFallbackToSystemInstaller("未检测到 Root 权限，已调用系统安装器");
                } else {
                    callback.onFailed("无法拉起系统安装器，请检查安装未知应用权限");
                }
            });
        });
    }

    public static boolean launchSystemInstaller(@NonNull Context context, @NonNull File apkFile) {
        try {
            if (!context.getPackageManager().canRequestPackageInstalls()) {
                showUnknownSourcesPermissionDialog(context, apkFile);
                return true;
            }
            Uri uri = FileProvider.getUriForFile(
                context,
                BuildConfig.APPLICATION_ID + ".fileprovider",
                apkFile
            );
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            return true;
        } catch (Throwable t) {
            Toast.makeText(context, "拉起系统安装器失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private static void showUnknownSourcesPermissionDialog(@NonNull Context context, @NonNull File apkFile) {
        if (context instanceof Activity activity && !activity.isFinishing() && !activity.isDestroyed()) {
            new AlertDialog.Builder(activity)
                .setTitle("需要安装未知应用权限")
                .setMessage("当前未获取到 Root 权限，使用系统安装器安装更新前需允许「安装未知应用」。\n\n授权后返回 HyperDusk 即可重新安装：" + apkFile.getName())
                .setPositiveButton("前往授权", (dialog, which) -> openInstallPermissionSettings(activity))
                .setNegativeButton("取消", null)
                .show();
        } else {
            openInstallPermissionSettings(context);
        }
    }

    private static void openInstallPermissionSettings(@NonNull Context context) {
        try {
            Intent intent = new Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + BuildConfig.APPLICATION_ID)
            );
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
        } catch (Throwable ignored) {
            Toast.makeText(context, "请在系统设置中允许安装未知应用", Toast.LENGTH_LONG).show();
        }
    }
}
