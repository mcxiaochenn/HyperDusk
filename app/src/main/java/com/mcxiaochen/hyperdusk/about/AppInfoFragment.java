/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.about;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;
import com.mcxiaochen.hyperdusk.prefs.LayoutPreference;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.update.UpdateConfig;

/** 关于页 → 应用信息二级页：沿用 DeviceInfoCard 同款信息卡布局集中展示框架、子功能与版本元数据。 */
public class AppInfoFragment extends SettingsPreferenceFragment
    implements Preference.OnPreferenceClickListener, Refreshable {

    private final Runnable mStatusListener = this::refreshStatus;

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_about_app_info;
    }

    @Override
    public void initPrefs() {
        bindClick("pref_copy_app_info");
        bindClick("pref_app_info_refresh");
        refreshStatus();
    }

    private void bindClick(String key) {
        Preference pref = findPreference(key);
        if (pref != null) {
            pref.setOnPreferenceClickListener(this);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        Application.addStatusListener(mStatusListener);
    }

    @Override
    public void onStop() {
        Application.removeStatusListener(mStatusListener);
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshStatus();
    }

    @Override
    public void refreshStatus() {
        LayoutPreference card = findPreference("pref_app_info_card");
        if (card == null) return;

        setCardText(card, R.id.app_info_framework_title, Application.getFrameworkSummary());
        setCardText(card, R.id.app_info_features_title, formatActiveFeatures());
        setCardText(card, R.id.app_info_version_title, formatVersionSummary());
        setCardText(card, R.id.app_info_build_time_title, BuildConfig.BUILD_TIME + " (" + BuildConfig.GIT_HASH + ")");
        setCardText(card, R.id.app_info_package_title, BuildConfig.APPLICATION_ID);
        setCardText(card, R.id.app_info_license_title, "AGPL-3.0");
    }

    private void setCardText(@NonNull LayoutPreference card, int viewId, @NonNull String text) {
        TextView tv = card.findViewById(viewId);
        if (tv != null) {
            tv.setText(text);
        }
    }

    @NonNull
    public static String formatActiveFeatures() {
        int enabled = 0;
        for (String key : HyperDuskKeys.FEATURE_KEYS) {
            if (PrefsBridge.getBoolean(key, HyperDuskKeys.defaultFeatureEnabled(key))) {
                enabled++;
            }
        }
        return enabled + " / " + HyperDuskKeys.FEATURE_KEYS.size();
    }

    @NonNull
    private static String formatVersionSummary() {
        String builtLabel = UpdateConfig.getChannelShortLabel(UpdateConfig.getDefaultChannel());
        return "v" + BuildConfig.VERSION_NAME + " [" + builtLabel + "] (#" + BuildConfig.VERSION_CODE + " · " + BuildConfig.GIT_HASH + ")";
    }

    @Override
    public boolean onPreferenceClick(@NonNull Preference preference) {
        String key = preference.getKey();
        if ("pref_copy_app_info".equals(key)) {
            copyAllInfo();
            return true;
        }
        if ("pref_app_info_refresh".equals(key)) {
            refreshStatus();
            if (isAdded()) {
                Toast.makeText(requireContext(), "已刷新应用信息", Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return false;
    }

    private void copyAllInfo() {
        Context context = getContext();
        if (context == null) return;
        String text = "HyperDusk " + formatVersionSummary() + "\n"
            + "Xposed 框架状态: " + Application.getFrameworkSummary() + "\n"
            + "已开启子功能: " + formatActiveFeatures() + "\n"
            + "构建时间: " + BuildConfig.BUILD_TIME + " (" + BuildConfig.GIT_HASH + ")\n"
            + "包名: " + BuildConfig.APPLICATION_ID + "\n"
            + "许可证: AGPL-3.0";
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("HyperDusk App Info", text));
            Toast.makeText(context, R.string.copy_ok, Toast.LENGTH_SHORT).show();
        }
    }
}
