/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.utils.ScopeRestartDialog;

/** 系统桌面 · 图标下沉手势功能页。 */
public class IconPullDownFeatureFragment extends BaseFeatureFragment {

    private static final String KEY_RESTART_SYSTEMUI = "pref_restart_systemui";
    private static final String KEY_RESTART_HOME = "pref_restart_home";

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_feature_icon_pulldown;
    }

    @Override
    protected String openTarget() {
        return "";
    }

    @Override
    public void initPrefs() {
        super.initPrefs();
        Preference restartSystemUi = findPreference(KEY_RESTART_SYSTEMUI);
        if (restartSystemUi != null) {
            restartSystemUi.setOnPreferenceClickListener(this);
        }
        Preference restartHome = findPreference(KEY_RESTART_HOME);
        if (restartHome != null) {
            restartHome.setOnPreferenceClickListener(this);
        }
        Preference master = findPreference(HyperDuskKeys.FEATURE_ICON_PULLDOWN);
        if (master != null) {
            master.setOnPreferenceChangeListener((pref, newValue) -> {
                if (newValue instanceof Boolean) {
                    bindStatus((Boolean) newValue);
                }
                return true;
            });
        }
    }

    @Override
    public boolean onPreferenceClick(Preference preference) {
        if (KEY_RESTART_SYSTEMUI.equals(preference.getKey())) {
            ScopeRestartDialog.showSingleScopeConfirm(requireContext(), HyperDuskKeys.PKG_SYSTEMUI);
            return true;
        }
        if (KEY_RESTART_HOME.equals(preference.getKey())) {
            ScopeRestartDialog.showSingleScopeConfirm(requireContext(), HyperDuskKeys.PKG_HOME);
            return true;
        }
        return super.onPreferenceClick(preference);
    }

    @Override
    protected void bindStatus() {
        boolean enabled = PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_ICON_PULLDOWN, false);
        bindStatus(enabled);
    }

    private void bindStatus(boolean featureEnabled) {
        boolean moduleEnabled = PrefsBridge.getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true);
        String stateText = (moduleEnabled && featureEnabled) ? "已开启" : "已关闭";
        bindStatusCard(
            "功能状态",
            stateText,
            "手势拦截",
            "SystemUI 输入监听就绪"
        );
    }
}
