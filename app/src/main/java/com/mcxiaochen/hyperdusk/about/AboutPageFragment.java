/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.about;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.recyclerview.widget.RecyclerView;

import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.utils.AppIntents;

/** 关于标签下方偏好卡：构建信息、项目链接与上游署名。 */
public class AboutPageFragment extends SettingsPreferenceFragment implements Preference.OnPreferenceClickListener, Refreshable {

    private static final String PROJECT_HOME = "https://github.com/mcxiaochenn/HyperDusk";
    private static final String PROJECT_ISSUES = PROJECT_HOME + "/issues";
    private static final String UPSTREAM = "https://github.com/ReChronoRain/HyperCeiler";

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_about;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        RecyclerView listView = getListView();
        if (listView != null) {
            // 嵌入外部 NestedScrollView 中时关闭内部滚动并按内容自适应高度。
            listView.setNestedScrollingEnabled(false);
            listView.setHasFixedSize(false);
            ViewGroup.LayoutParams lp = listView.getLayoutParams();
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                listView.setLayoutParams(lp);
            }
        }
    }

    @Override
    public void initPrefs() {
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
        Preference buildTime = findPreference("pref_about_build_time");
        if (buildTime != null) buildTime.setSummary(BuildConfig.BUILD_TIME);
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
