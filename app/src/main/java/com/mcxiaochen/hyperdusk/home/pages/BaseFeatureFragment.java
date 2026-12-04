/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import android.widget.Toast;

import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;
import com.mcxiaochen.hyperdusk.utils.AppIntents;

/** 三级功能页基类：开关 + 当前配置 + 跳转系统设置。 */
public abstract class BaseFeatureFragment extends SettingsPreferenceFragment
    implements Preference.OnPreferenceClickListener {

    protected abstract String openTarget();

    @Override
    public void initPrefs() {
        Preference open = findPreference("pref_open_settings");
        if (open != null) open.setOnPreferenceClickListener(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        bindStatus();
    }

    @Override
    public boolean onPreferenceClick(Preference preference) {
        if ("pref_open_settings".equals(preference.getKey())) {
            if (!AppIntents.openSettings(requireContext(), openTarget()) && isAdded()) {
                Toast.makeText(requireContext(), "无法打开目标页面，请检查对应系统应用是否可用", Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return false;
    }

    protected abstract void bindStatus();

    protected void setSummary(String key, String summary) {
        Preference preference = findPreference(key);
        if (preference != null) preference.setSummary(summary);
    }
}
