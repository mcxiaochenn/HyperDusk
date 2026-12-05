/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import com.mcxiaochen.hyperdusk.R;

/** 主题商店本地导入功能页。 */
public class ThemeImportFeatureFragment extends BaseFeatureFragment {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_feature_theme_import;
    }

    @Override
    protected String openTarget() {
        return "thememanager";
    }

    @Override
    protected void bindStatus() {
        // 作用范围与边界说明已由底部 NotePreference 静态展示，无需在状态卡中占位。
    }
}
