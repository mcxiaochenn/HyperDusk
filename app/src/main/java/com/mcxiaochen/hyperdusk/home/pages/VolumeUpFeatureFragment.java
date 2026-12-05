/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.utils.ModuleInfo;

/** 双击音量上键功能页。 */
public class VolumeUpFeatureFragment extends BaseFeatureFragment {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_feature_volume_up;
    }

    @Override
    protected String openTarget() {
        return "shortcut";
    }

    @Override
    protected void bindStatus() {
        bindStatusCard("当前绑定动作", ModuleInfo.volumeUpAction(requireContext()), null, null);
    }
}
