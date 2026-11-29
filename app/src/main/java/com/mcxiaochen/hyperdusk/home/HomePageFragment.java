/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;

/** 主页标签：系统界面分类入口。 */
public class HomePageFragment extends SettingsPreferenceFragment {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_home;
    }
}
