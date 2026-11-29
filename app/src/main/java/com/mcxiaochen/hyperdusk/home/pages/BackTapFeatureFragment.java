/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.utils.ModuleInfo;

/** 背部轻敲 · 手电筒功能页。 */
public class BackTapFeatureFragment extends BaseFeatureFragment {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_feature_back_tap;
    }

    @Override
    protected String openTarget() {
        return "backtap";
    }

    @Override
    protected void bindStatus() {
        setSummary("pref_back_double", ModuleInfo.backDoubleTapAction(requireContext()));
        setSummary("pref_back_triple", ModuleInfo.backTripleTapAction(requireContext()));
    }
}
