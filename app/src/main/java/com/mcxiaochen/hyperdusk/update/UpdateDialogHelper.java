/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.update;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.utils.AppIntents;

import java.io.File;
import java.util.Locale;

import fan.appcompat.app.AlertDialog;

/**
 * 统一的检查更新 / 下载进度 / Root 静默与降级安装对话框控制器。
 */
public final class UpdateDialogHelper {

    private UpdateDialogHelper() {
    }

    public static void checkAndShow(@Nullable Context context) {
        if (context == null) return;
        Activity activity = findActivity(context);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        UpdateConfig.ensureInitialized(activity);
        String channel = UpdateConfig.getChannel();
        String mirror = UpdateConfig.getMirror(activity);

        AlertDialog checkingDialog = new AlertDialog.Builder(activity)
            .setTitle("正在检查更新")
            .setMessage("当前版本：v" + BuildConfig.VERSION_NAME + " [" + UpdateConfig.getChannelShortLabel(UpdateConfig.getDefaultChannel()) + "] (#"
                + BuildConfig.VERSION_CODE + " · " + BuildConfig.GIT_HASH + ")\n"
                + "目标通道：" + UpdateConfig.getChannelLabel(channel) + "\n"
                + "更新渠道：" + UpdateConfig.getMirrorLabel(mirror))
            .setCancelable(true)
            .create();
        checkingDialog.show();

        UpdateChecker.check(activity, new UpdateChecker.Callback() {
            @Override
            public void onSuccess(@NonNull UpdateInfo info) {
                if (!isActivityAlive(activity)) return;
                if (checkingDialog.isShowing()) checkingDialog.dismiss();
                showCheckResultDialog(activity, info);
            }

            @Override
            public void onError(@NonNull String message) {
                if (!isActivityAlive(activity)) return;
                if (checkingDialog.isShowing()) checkingDialog.dismiss();
                showErrorDialog(activity, message);
            }
        });
    }

    private static void showCheckResultDialog(@NonNull Activity activity, @NonNull UpdateInfo info) {
        String localBuiltChannel = UpdateConfig.getDefaultChannel();
        boolean hasUpdate = info.isUpdateAvailable(
            BuildConfig.VERSION_CODE,
            BuildConfig.VERSION_NAME,
            BuildConfig.GIT_HASH,
            localBuiltChannel
        );
        boolean channelSwitch = info.isChannelSwitch(localBuiltChannel);
        boolean downgrade = info.isDowngrade(BuildConfig.VERSION_CODE);

        StringBuilder msg = new StringBuilder();
        msg.append("当前版本：v").append(BuildConfig.VERSION_NAME)
            .append(" [").append(UpdateConfig.getChannelShortLabel(localBuiltChannel)).append("]")
            .append(" (#").append(BuildConfig.VERSION_CODE).append(" · ").append(BuildConfig.GIT_HASH).append(")\n");
        msg.append("远端版本：").append(info.formatDisplayVersion()).append('\n');
        String remoteChannelLabel = info.graduatedFromBeta
            ? UpdateConfig.getChannelLabel(info.channel) + "（由预览版自动毕业）"
            : UpdateConfig.getChannelLabel(info.channel);
        msg.append("远端通道 / 渠道：")
            .append(remoteChannelLabel)
            .append(" / ")
            .append(UpdateConfig.getMirrorLabel(info.mirror));
        if (info.sizeBytes > 0) {
            msg.append("\n包体积：").append(formatBytes(info.sizeBytes));
        }
        if (!TextUtils.isEmpty(info.buildTime)) {
            msg.append("\n发布时间：").append(info.buildTime);
        }
        if (info.graduatedFromBeta) {
            msg.append("\n\n说明：当前预览版周期已毕业为更新的正式版；你的更新通道仍保持「预览版（Beta）」，后续发布新 Beta 时将继续自动跟进。");
        }
        if (hasUpdate && downgrade) {
            msg.append("\n\n提示：目标版本低于当前构建号，有 Root 权限将通过 pm install -r -d 无损降级覆盖；无 Root 需先卸载后再安装。");
        }
        if (!TextUtils.isEmpty(info.changelog)) {
            msg.append("\n\n更新说明：\n").append(info.changelog.trim());
        }

        if (hasUpdate) {
            String title;
            String positiveLabel;
            if (info.graduatedFromBeta) {
                title = "发现已毕业的正式版";
                positiveLabel = "下载并更新";
            } else if (channelSwitch) {
                title = "切换到" + UpdateConfig.getChannelLabel(info.channel);
                positiveLabel = "下载并切换";
            } else {
                title = "发现新版本";
                positiveLabel = "下载并更新";
            }
            new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(msg.toString())
                .setPositiveButton(positiveLabel, (d, w) -> startDownloadAndInstall(activity, info))
                .setNeutralButton("浏览器打开", (d, w) -> AppIntents.openUrl(
                    activity,
                    !TextUtils.isEmpty(info.releasePageUrl) ? info.releasePageUrl : info.downloadUrl
                ))
                .setNegativeButton("稍后", null)
                .show();
        } else {
            new AlertDialog.Builder(activity)
                .setTitle("已是最新版本")
                .setMessage(msg.toString())
                .setPositiveButton("确定", null)
                .setNeutralButton("重新下载覆盖", (d, w) -> startDownloadAndInstall(activity, info))
                .show();
        }
    }

    private static void startDownloadAndInstall(@NonNull Activity activity, @NonNull UpdateInfo info) {
        if (!isActivityAlive(activity)) return;

        final UpdateDownloader.DownloadHandle[] handleRef = new UpdateDownloader.DownloadHandle[1];
        AlertDialog progressDialog = new AlertDialog.Builder(activity)
            .setTitle("正在下载安装包")
            .setMessage("准备连接下载节点…\n" + info.fileName)
            .setCancelable(false)
            .setNegativeButton("取消", (dialog, which) -> {
                if (handleRef[0] != null) handleRef[0].cancel();
            })
            .create();
        progressDialog.show();

        handleRef[0] = UpdateDownloader.download(activity, info, new UpdateDownloader.Callback() {
            @Override
            public void onProgress(long downloadedBytes, long totalBytes) {
                if (!isActivityAlive(activity) || !progressDialog.isShowing()) return;
                if (totalBytes > 0) {
                    int percent = (int) Math.min(100L, (downloadedBytes * 100L) / totalBytes);
                    progressDialog.setMessage(
                        info.fileName + "\n" + percent + "% (" + formatBytes(downloadedBytes)
                            + " / " + formatBytes(totalBytes) + ")"
                    );
                } else {
                    progressDialog.setMessage(info.fileName + "\n已下载 " + formatBytes(downloadedBytes));
                }
            }

            @Override
            public void onSuccess(@NonNull File apkFile) {
                if (!isActivityAlive(activity)) return;
                if (progressDialog.isShowing()) progressDialog.dismiss();
                startInstallFlow(activity, apkFile);
            }

            @Override
            public void onCancelled() {
                if (!isActivityAlive(activity)) return;
                if (progressDialog.isShowing()) progressDialog.dismiss();
                Toast.makeText(activity, "已取消下载", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onError(@NonNull String message) {
                if (!isActivityAlive(activity)) return;
                if (progressDialog.isShowing()) progressDialog.dismiss();
                showErrorDialog(activity, message);
            }
        });
    }

    private static void startInstallFlow(@NonNull Activity activity, @NonNull File apkFile) {
        AlertDialog installingDialog = new AlertDialog.Builder(activity)
            .setTitle("正在安装更新")
            .setMessage("正在检测 Root 权限…\n如支持 Root 将静默安装，完成后应用可能短暂退出。")
            .setCancelable(false)
            .create();
        installingDialog.show();

        UpdateInstaller.install(activity, apkFile, new UpdateInstaller.InstallCallback() {
            @Override
            public void onInstallingSilently() {
                if (isActivityAlive(activity) && installingDialog.isShowing()) {
                    installingDialog.setMessage("已获取 Root 权限，正在静默安装…\n若安装失败将自动切换为系统安装器。");
                }
            }

            @Override
            public void onSilentInstallSuccess() {
                if (isActivityAlive(activity) && installingDialog.isShowing()) {
                    installingDialog.dismiss();
                }
                Toast.makeText(activity, "静默安装完成", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onFallbackToSystemInstaller(@NonNull String reason) {
                if (isActivityAlive(activity) && installingDialog.isShowing()) {
                    installingDialog.dismiss();
                }
                Toast.makeText(activity, reason, Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onFailed(@NonNull String reason) {
                if (isActivityAlive(activity) && installingDialog.isShowing()) {
                    installingDialog.dismiss();
                }
                showErrorDialog(activity, reason);
            }
        });
    }

    private static void showErrorDialog(@NonNull Activity activity, @NonNull String message) {
        new AlertDialog.Builder(activity)
            .setTitle("检查更新提示")
            .setMessage(message)
            .setPositiveButton("前往 Releases", (d, w) -> AppIntents.openUrl(activity, UpdateConfig.getGithubReleasesWebUrl()))
            .setNegativeButton("关闭", null)
            .show();
    }

    private static boolean isActivityAlive(@Nullable Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    @Nullable
    private static Activity findActivity(@Nullable Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    @NonNull
    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.ROOT, "%.1f KB", kb);
        double mb = kb / 1024.0;
        return String.format(Locale.ROOT, "%.2f MB", mb);
    }
}
