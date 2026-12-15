/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import com.mcxiaochen.hyperdusk.R;

/** 系统桌面分类页。 */
public class HomeCategoryPageFragment extends CategoryPageFragment {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_miui_home;
    }
}
