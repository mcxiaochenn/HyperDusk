/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.settings;

import android.graphics.Rect;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.SwitchPreference;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.base.BasePreferenceFragment;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.ui.HomePageActivity;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.update.UpdateConfig;
import com.mcxiaochen.hyperdusk.update.UpdateDialogHelper;
import com.mcxiaochen.hyperdusk.utils.AppIntents;
import com.mcxiaochen.hyperdusk.utils.ScopeRestartDialog;

import fan.internal.utils.ViewUtils;
import fan.preference.DropDownPreference;

/** 设置标签：直接复用 HyperCeiler BasePreferenceFragment 架构，绑定 HyperDusk 模块、更新与显示开关。 */
public class SettingsFragment extends BasePreferenceFragment
    implements Preference.OnPreferenceClickListener, Refreshable {

    private SwitchPreference mFloatBottomPreference;
    private DropDownPreference mUpdateChannelPreference;
    private DropDownPreference mUpdateMirrorPreference;

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_settings;
    }

    @Override
    public void initPrefs() {
        UpdateConfig.ensureInitialized(requireContext());
        bind("pref_restart_scopes");
        bind("pref_accessibility");
        bind("pref_refresh_status");
        bind("pref_check_update");

        mUpdateChannelPreference = findPreference(HyperDuskKeys.PREF_UPDATE_CHANNEL);
        if (mUpdateChannelPreference != null) {
            mUpdateChannelPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                if (newValue instanceof String channel) {
                    preference.setSummary(UpdateConfig.getChannelSummary(channel));
                }
                return true;
            });
        }

        mUpdateMirrorPreference = findPreference(HyperDuskKeys.PREF_UPDATE_MIRROR);
        if (mUpdateMirrorPreference != null) {
            mUpdateMirrorPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                if (newValue instanceof String mirror) {
                    preference.setSummary(UpdateConfig.getMirrorSummary(mirror));
                }
                return true;
            });
        }

        mFloatBottomPreference = findPreference(HomePageActivity.PREF_FLOAT_NAV);
        if (mFloatBottomPreference != null) {
            mFloatBottomPreference.setChecked(PrefsBridge.getBoolean(HomePageActivity.PREF_FLOAT_NAV, false));
            mFloatBottomPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                if (newValue instanceof Boolean enabled && getActivity() instanceof HomePageActivity activity) {
                    activity.updateNavigationStyle(enabled);
                }
                return true;
            });
        }
        updateStatus();
    }

    private void bind(String key) {
        Preference preference = findPreference(key);
        if (preference != null) {
            preference.setOnPreferenceClickListener(this);
        }
    }

    @Override
    public void refreshStatus() {
        updateStatus();
    }

    @Override
    public void onResume() {
        super.onResume();
        updateStatus();
    }

    @Override
    public void onContentInsetChanged(Rect rect) {
        super.onContentInsetChanged(rect);
        if (getListView() != null) {
            ViewUtils.RelativePadding relativePadding = new ViewUtils.RelativePadding(getListView());
            boolean isLayoutRtl = ViewUtils.isLayoutRtl(getListView());
            relativePadding.start += isLayoutRtl ? rect.right : rect.left;
            relativePadding.end += isLayoutRtl ? rect.left : rect.right;
            relativePadding.bottom = rect.top;
            relativePadding.applyToView(getListView());
        }
    }

    private void updateStatus() {
        Preference framework = findPreference("pref_framework_status");
        if (framework != null) {
            framework.setSummary(Application.getFrameworkSummary());
        }
        Preference active = findPreference("pref_active_features");
        if (active != null) {
            int enabled = 0;
            for (String key : HyperDuskKeys.FEATURE_KEYS) {
                if (PrefsBridge.getBoolean(key, true)) {
                    enabled++;
                }
            }
            active.setSummary(enabled + " / " + HyperDuskKeys.FEATURE_KEYS.size());
        }
        String channel = UpdateConfig.getChannel();
        if (mUpdateChannelPreference != null) {
            mUpdateChannelPreference.setValue(channel);
            mUpdateChannelPreference.setSummary(UpdateConfig.getChannelSummary(channel));
        }
        if (getContext() != null) {
            String mirror = UpdateConfig.getMirror(getContext());
            if (mUpdateMirrorPreference != null) {
                mUpdateMirrorPreference.setValue(mirror);
                mUpdateMirrorPreference.setSummary(UpdateConfig.getMirrorSummary(mirror));
            }
        }
        Preference checkUpdate = findPreference("pref_check_update");
        if (checkUpdate != null) {
            checkUpdate.setSummary("当前版本：v" + BuildConfig.VERSION_NAME + " (#" + BuildConfig.VERSION_CODE + " · " + BuildConfig.GIT_HASH + ")");
        }
    }

    @Override
    public boolean onPreferenceClick(@NonNull Preference preference) {
        String key = preference.getKey();
        if (key == null) return false;
        switch (key) {
            case "pref_restart_scopes":
                ScopeRestartDialog.show(requireContext());
                return true;
            case "pref_accessibility":
                AppIntents.openSettings(requireContext(), "accessibility");
                return true;
            case "pref_refresh_status":
                updateStatus();
                toast("已刷新模块状态");
                return true;
            case "pref_check_update":
                UpdateDialogHelper.checkAndShow(requireContext());
                return true;
            default:
                return false;
        }
    }

    private void toast(String text) {
        if (isAdded()) {
            Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
        }
    }
}
