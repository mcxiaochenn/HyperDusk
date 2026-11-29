/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;

/** 二级分类页基类：只负责把 XML 渲染成偏好页。 */
public abstract class CategoryPageFragment extends SettingsPreferenceFragment {

    protected void bind(String key) {
        Preference preference = findPreference(key);
        if (preference != null) preference.setOnPreferenceClickListener(null);
    }
}
