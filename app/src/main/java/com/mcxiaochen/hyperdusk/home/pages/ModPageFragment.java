/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import com.mcxiaochen.hyperdusk.R;

/** 魔改向二级分类页。 */
public class ModPageFragment extends CategoryPageFragment {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_mod;
    }
}
