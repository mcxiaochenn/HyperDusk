/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.settings;

import android.app.Activity;
import android.widget.Toast;

import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;
import com.mcxiaochen.hyperdusk.ui.HomePageActivity;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.utils.AppIntents;
import com.mcxiaochen.hyperdusk.utils.RootShell;

import java.util.ArrayList;
import java.util.List;

import fan.appcompat.app.AlertDialog;

/** 设置标签：模块状态、界面偏好、作用域重启与系统入口。 */
public class SettingsFragment extends SettingsPreferenceFragment implements Preference.OnPreferenceClickListener, Refreshable {

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_settings;
    }

    @Override
    public void initPrefs() {
        bind("pref_framework_status");
        bind("pref_restart_scopes");
        bind("pref_accessibility");
        bind("pref_refresh_status");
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
        Preference framework = findPreference("pref_framework_status");
        if (framework != null) framework.setSummary(Application.getFrameworkSummary());
        Preference module = findPreference("pref_module_enabled");
        if (module != null) module.setSummary("关闭后三项功能立即停用");
        Preference active = findPreference("pref_active_features");
        if (active != null) {
            int enabled = 0;
            for (String key : HyperDuskKeys.FEATURE_KEYS) {
                if (PrefsBridge.getBoolean(key, true)) enabled++;
            }
            active.setSummary(enabled + " / " + HyperDuskKeys.FEATURE_KEYS.size());
        }
    }

    @Override
    public boolean onPreferenceClick(Preference preference) {
        String key = preference.getKey();
        if (key == null) return false;
        switch (key) {
            case "pref_restart_scopes":
                confirmRestart();
                return true;
            case "pref_accessibility":
                AppIntents.openSettings(requireContext(), "accessibility");
                return true;
            case "pref_refresh_status":
                updateStatus();
                toast("已刷新模块状态");
                return true;
            default:
                return false;
        }
    }

    private void confirmRestart() {
        List<String> allScopes = new ArrayList<>(HyperDuskKeys.MODULE_SCOPES);
        CharSequence[] labels = new CharSequence[allScopes.size()];
        for (int i = 0; i < allScopes.size(); i++) labels[i] = scopeTitle(allScopes.get(i));
        boolean[] checked = new boolean[allScopes.size()];
        for (int i = 0; i < checked.length; i++) checked[i] = true;

        new AlertDialog.Builder(requireContext())
            .setTitle("重启作用域")
            .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
            .setPositiveButton("确定", (dialog, which) -> {
                List<String> selected = new ArrayList<>();
                for (int i = 0; i < checked.length; i++) {
                    if (checked[i]) selected.add(allScopes.get(i));
                }
                if (!selected.isEmpty()) doRestart(selected);
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private static String scopeTitle(String scope) {
        switch (scope) {
            case HyperDuskKeys.PKG_SYSTEM:
                return "系统框架（软重启）";
            case HyperDuskKeys.PKG_SETTINGS:
                return "系统设置";
            case HyperDuskKeys.PKG_SYSTEMUI:
                return "系统界面";
            case HyperDuskKeys.PKG_SECURITYCORE:
                return "安全核心（快捷手势宿主）";
            case HyperDuskKeys.PKG_THEMEMANAGER:
                return "主题商店";
            default:
                return scope;
        }
    }

    private void doRestart(List<String> scopes) {
        new Thread(() -> {
            RootShell.Result result = RootShell.restartScopes(scopes);
            Activity activity = getActivity();
            if (activity == null) return;
            activity.runOnUiThread(() -> toast(result.message));
        }, "hyperdusk-restart").start();
    }

    private void toast(String text) {
        if (isAdded()) Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
    }
}
