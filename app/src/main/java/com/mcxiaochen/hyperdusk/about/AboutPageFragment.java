/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.about;

import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.utils.AppIntents;

/** 关于标签：版本、模块信息、上游署名与项目链接。 */
public class AboutPageFragment extends SettingsPreferenceFragment implements Preference.OnPreferenceClickListener, Refreshable {

    private static final String PROJECT_HOME = "https://github.com/mcxiaochenn/HyperDusk";
    private static final String PROJECT_ISSUES = PROJECT_HOME + "/issues";
    private static final String UPSTREAM = "https://github.com/ReChronoRain/HyperCeiler";

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_about;
    }

    @Override
    public void initPrefs() {
        bind("pref_about_framework");
        bind("pref_about_project");
        bind("pref_about_issues");
        bind("pref_about_upstream");
        bind("pref_about_license");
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
        Preference framework = findPreference("pref_about_framework");
        if (framework != null) framework.setSummary(Application.getFrameworkSummary());
        Preference device = findPreference("pref_about_device");
        if (device != null) device.setSummary(android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        Preference system = findPreference("pref_about_system");
        if (system != null) system.setSummary("HyperOS 4 · Android " + android.os.Build.VERSION.RELEASE);
    }

    @Override
    public boolean onPreferenceClick(Preference preference) {
        String key = preference.getKey();
        if (key == null) return false;
        switch (key) {
            case "pref_about_project":
                return AppIntents.openUrl(requireContext(), PROJECT_HOME);
            case "pref_about_issues":
                return AppIntents.openUrl(requireContext(), PROJECT_ISSUES);
            case "pref_about_upstream":
                return AppIntents.openUrl(requireContext(), UPSTREAM);
            case "pref_about_license":
                return AppIntents.openUrl(requireContext(), PROJECT_HOME + "/blob/main/THIRD_PARTY_NOTICES.md");
            default:
                return false;
        }
    }
}
