/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.ui;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.about.AboutPageFragment;
import com.mcxiaochen.hyperdusk.utils.AppIntents;

import fan.appcompat.app.ActionBar;
import fan.appcompat.app.AlertDialog;
import fan.appcompat.app.Fragment;

/** 关于标签外壳：HyperCeiler 风格品牌头图卡 + 设备信息卡 + 下方偏好列表。 */
public class AboutTabFragment extends Fragment implements Refreshable {

    private static final String RELEASES_URL = "https://github.com/mcxiaochenn/HyperDusk/releases";

    private TextView mFrameworkTitleView;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setThemeRes(R.style.NavigatorContentTheme);
    }

    @Override
    public View onInflateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_about_page, container, false);
    }

    @Override
    public void onViewInflated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewInflated(view, savedInstanceState);
        ActionBar actionBar = getActionBar();
        if (actionBar != null) {
            actionBar.setTitle(R.string.navigation_about_title);
        }
        setExtraHorizontalPaddingEnable(true);

        NestedScrollView scrollView = view.findViewById(R.id.scrollview);
        if (scrollView != null) {
            registerCoordinateScrollView(scrollView);
        }

        bindHeaderAndDeviceCard(view);
        getChildFragmentManager()
            .beginTransaction()
            .replace(R.id.prefs_container, new AboutPageFragment())
            .commit();
    }

    private void bindHeaderAndDeviceCard(@NonNull View view) {
        TextView versionText = view.findViewById(R.id.app_version_text);
        if (versionText != null) {
            versionText.setText("v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.GIT_HASH + ")");
        }

        View checkUpdateBtn = view.findViewById(R.id.btn_check_update);
        if (checkUpdateBtn != null) {
            checkUpdateBtn.setOnClickListener(v -> showCheckUpdateDialog());
        }

        TextView deviceName = view.findViewById(R.id.device_name);
        if (deviceName != null) {
            deviceName.setText(Build.MANUFACTURER + " " + Build.MODEL);
        }

        TextView deviceTitle = view.findViewById(R.id.device_info_device_title);
        if (deviceTitle != null) {
            deviceTitle.setText(Build.DEVICE + " (" + Build.MODEL + ")");
        }

        TextView androidTitle = view.findViewById(R.id.device_info_android_title);
        if (androidTitle != null) {
            androidTitle.setText("Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        }

        TextView osTitle = view.findViewById(R.id.device_info_os_title);
        if (osTitle != null) {
            osTitle.setText(resolveHyperOsVersion());
        }

        mFrameworkTitleView = view.findViewById(R.id.device_info_framework_title);
        updateFrameworkStatus();
    }

    private void showCheckUpdateDialog() {
        if (!isAdded()) return;
        new AlertDialog.Builder(requireContext())
            .setTitle("检查更新")
            .setMessage("当前版本：v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.GIT_HASH + ")\n\n应用内检查更新功能将在下一轮版本中接入，目前可前往 GitHub Releases 查看最新发布。")
            .setPositiveButton("前往 Releases", (dialog, which) -> AppIntents.openUrl(requireContext(), RELEASES_URL))
            .setNegativeButton("关闭", null)
            .show();
    }

    @SuppressLint("PrivateApi")
    private static String resolveHyperOsVersion() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String osVersion = (String) sp.getMethod("get", String.class, String.class)
                .invoke(null, "ro.mi.os.version.incremental", "");
            if (!TextUtils.isEmpty(osVersion)) return osVersion;
            String osName = (String) sp.getMethod("get", String.class, String.class)
                .invoke(null, "ro.mi.os.version.name", "");
            if (!TextUtils.isEmpty(osName)) return "HyperOS " + osName;
        } catch (Throwable ignored) {
        }
        return !TextUtils.isEmpty(Build.DISPLAY) ? Build.DISPLAY : "HyperOS 4";
    }

    private void updateFrameworkStatus() {
        if (mFrameworkTitleView != null) {
            mFrameworkTitleView.setText(Application.getFrameworkSummary());
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        updateFrameworkStatus();
    }

    @Override
    public void refreshStatus() {
        refreshChildStatus();
    }

    public void refreshChildStatus() {
        updateFrameworkStatus();
        ChildStatusBridge.refresh(this);
    }
}
