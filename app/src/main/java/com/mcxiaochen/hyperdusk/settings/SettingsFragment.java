/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.settings;

import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.recyclerview.widget.RecyclerView;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;
import com.mcxiaochen.hyperdusk.ui.HomePageActivity;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.utils.AppIntents;
import com.mcxiaochen.hyperdusk.utils.ScopeRestartDialog;

/** 设置标签：模块状态、界面偏好、作用域重启与系统入口。 */
public class SettingsFragment extends SettingsPreferenceFragment implements Preference.OnPreferenceClickListener, Refreshable {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_settings;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        RecyclerView listView = getListView();
        if (listView != null) {
            listView.setClipToPadding(false);
            listView.setPadding(
                listView.getPaddingLeft(),
                listView.getPaddingTop(),
                listView.getPaddingRight(),
                getResources().getDimensionPixelSize(R.dimen.my_card_bottom)
            );
            if (getParentFragment() instanceof fan.appcompat.app.Fragment parent) {
                parent.registerCoordinateScrollView(listView);
            }
        }
    }

    @Override
    public void initPrefs() {
        bind("pref_framework_status");
        bind("pref_restart_scopes");
        bind("pref_accessibility");
        bind("pref_refresh_status");

        Preference floatNav = findPreference(HomePageActivity.PREF_FLOAT_NAV);
        if (floatNav != null) {
            floatNav.setOnPreferenceChangeListener((pref, newValue) -> {
                if (newValue instanceof Boolean && getActivity() instanceof HomePageActivity activity) {
                    activity.updateNavigationStyle((Boolean) newValue);
                }
                return true;
            });
        }
    }

    private void bind(String key) {
        Preference preference = findPreference(key);
        if (preference != null) preference.setOnPreferenceClickListener(this);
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

    private void updateStatus() {
        Preference framework = findPreference("pref_framework_status");
        if (framework != null) framework.setSummary(Application.getFrameworkSummary());
        Preference module = findPreference("pref_module_enabled");
        if (module != null) module.setSummary("关闭后三项功能立即停用");
        Preference active = findPreference("pref_active_features");
        if (active != null) {
            int enabled = 0;
            for (String key : HyperDuskKeys.FEATURE_KEYS) {
                if (PrefsBridge.getBoolean(key, true)) enabled++;
            }
            active.setSummary(enabled + " / " + HyperDuskKeys.FEATURE_KEYS.size());
        }
    }

    @Override
    public boolean onPreferenceClick(Preference preference) {
        String key = preference.getKey();
        if (key == null) return false;
        switch (key) {
            case "pref_restart_scopes":
                confirmRestart();
                return true;
            case "pref_accessibility":
                AppIntents.openSettings(requireContext(), "accessibility");
                return true;
            case "pref_refresh_status":
                updateStatus();
                toast("已刷新模块状态");
                return true;
            default:
                return false;
        }
    }

    private void confirmRestart() {
        ScopeRestartDialog.show(requireContext());
    }

    private void toast(String text) {
        if (isAdded()) Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
    }
}
