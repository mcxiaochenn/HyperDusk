/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 轻量应用图标/名称加载器（原 HyperCeiler 版本依赖 appiconloader，这里用 PackageManager 简化）。 */
public final class IconTitleLoader {

    public record Info(Drawable icon, CharSequence label) {
    }

    public interface Callback {
        void onLoaded(Info info);
    }

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private IconTitleLoader() {
    }

    public static void load(Context context, String packageName, int iconSize, Callback callback) {
        if (context == null || packageName == null || callback == null) return;
        Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                PackageManager pm = appContext.getPackageManager();
                Drawable icon = pm.getApplicationIcon(packageName);
                CharSequence label = pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0));
                MAIN.post(() -> callback.onLoaded(new Info(icon, label)));
            } catch (Throwable ignored) {
                // 包不存在时保留占位图标。
            }
        });
    }
}
