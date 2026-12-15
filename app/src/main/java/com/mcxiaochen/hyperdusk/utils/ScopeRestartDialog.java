/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.utils;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;

import java.util.ArrayList;
import java.util.List;

import fan.appcompat.app.AlertDialog;

/** 作用域多选重启弹窗（供主页顶栏菜单与设置页复用）。 */
public final class ScopeRestartDialog {

    private ScopeRestartDialog() {
    }

    public static void show(@NonNull Context context) {
        List<String> allScopes = new ArrayList<>(HyperDuskKeys.MODULE_SCOPES);
        CharSequence[] labels = new CharSequence[allScopes.size()];
        boolean[] checked = new boolean[allScopes.size()];
        for (int i = 0; i < allScopes.size(); i++) {
            labels[i] = scopeTitle(allScopes.get(i));
            checked[i] = true;
        }

        new AlertDialog.Builder(context)
            .setTitle("重启作用域")
            .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
            .setPositiveButton("确定", (dialog, which) -> {
                List<String> selected = new ArrayList<>();
                for (int i = 0; i < checked.length; i++) {
                    if (checked[i]) selected.add(allScopes.get(i));
                }
                if (!selected.isEmpty()) restartScopes(context, selected);
            })
            .setNegativeButton("取消", null)
            .show();
    }

    public static void showSingleScopeConfirm(@NonNull Context context, @NonNull String scope) {
        String title = scopeTitle(scope);
        new AlertDialog.Builder(context)
            .setTitle("重启" + title)
            .setMessage("将强制停止并重启 " + title + "（" + scope + "）以加载最新配置。")
            .setPositiveButton("确定", (dialog, which) ->
                restartScopes(context, java.util.Collections.singletonList(scope)))
            .setNegativeButton("取消", null)
            .show();
    }

    private static void restartScopes(@NonNull Context context, @NonNull List<String> scopes) {
        Context appContext = context.getApplicationContext();
        Activity activity = findActivity(context);
        new Thread(() -> {
            RootShell.Result result = RootShell.restartScopes(scopes);
            if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                activity.runOnUiThread(() ->
                    Toast.makeText(activity, result.message, Toast.LENGTH_SHORT).show());
            } else {
                android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
                main.post(() -> Toast.makeText(appContext, result.message, Toast.LENGTH_SHORT).show());
            }
        }, "hyperdusk-restart").start();
    }

    @Nullable
    private static Activity findActivity(@Nullable Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    public static String scopeTitle(String scope) {
        switch (scope) {
            case HyperDuskKeys.PKG_SYSTEM:
                return "系统框架（软重启）";
            case HyperDuskKeys.PKG_SETTINGS:
                return "系统设置";
            case HyperDuskKeys.PKG_SYSTEMUI:
                return "系统界面";
            case HyperDuskKeys.PKG_SECURITYCORE:
                return "安全核心（快捷手势宿主）";
            case HyperDuskKeys.PKG_THEMEMANAGER:
                return "主题商店";
            case HyperDuskKeys.PKG_HOME:
                return "系统桌面";
            default:
                return scope;
        }
    }
}
