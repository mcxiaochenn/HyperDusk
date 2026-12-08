/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.utils.ScopeManager;
import com.mcxiaochen.hyperdusk.utils.ScopeRestartDialog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * 功能页 -> 魔改向 -> 为设备原生适配 OPPO 耳机控制。
 *
 * <p>集中承载整套默认关闭的功能开关、宿主作用域与实时会话状态卡片、一键重启相关作用域，
 * 以及面向普通用户协助新机型适配的「一键提取耳机适配信息与日志」工具。
 */
public class OppoHeadsetFeatureFragment extends BaseFeatureFragment {

    private static final String KEY_RESTART_SCOPES = "pref_restart_headset_scopes";
    private static final String KEY_EXPORT_DIAG = "pref_export_headset_diag";

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<String> mBtPermissionLauncher =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (!isAdded()) return;
            if (granted) {
                Activity activity = getActivity();
                if (activity != null) {
                    HeadsetDiagnosticExporter.startInteractiveExport(activity);
                }
            } else {
                Toast.makeText(
                    requireContext(),
                    "需要授予「附近设备（蓝牙连接）」权限才能采集耳机蓝牙特征与握手信息",
                    Toast.LENGTH_LONG
                ).show();
            }
        });

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_feature_oppo_headset;
    }

    @Override
    protected String openTarget() {
        return "bluetooth";
    }

    @Override
    public void initPrefs() {
        super.initPrefs();

        Preference restartPref = findPreference(KEY_RESTART_SCOPES);
        if (restartPref != null) {
            restartPref.setOnPreferenceClickListener(this);
        }

        Preference exportPref = findPreference(KEY_EXPORT_DIAG);
        if (exportPref != null) {
            exportPref.setOnPreferenceClickListener(this);
        }

        String[] switchKeys = {
            HyperDuskKeys.FEATURE_OPPO_HEADSET,
            HyperDuskKeys.FEATURE_OPPO_HEADSET_ARTWORK,
            HyperDuskKeys.FEATURE_OPPO_HEADSET_ISLAND,
            HyperDuskKeys.FEATURE_OPPO_HEADSET_POPUP
        };
        for (String key : switchKeys) {
            Preference sw = findPreference(key);
            if (sw != null) {
                sw.setOnPreferenceChangeListener((preference, newValue) -> {
                    mMainHandler.postDelayed(() -> {
                        if (isAdded()) bindStatus();
                    }, 120L);
                    return true;
                });
            }
        }
    }

    @Override
    public boolean onPreferenceClick(Preference preference) {
        String key = preference.getKey();
        if (KEY_RESTART_SCOPES.equals(key)) {
            List<String> targets = new ArrayList<>(Arrays.asList(
                HyperDuskKeys.PKG_XIAOMI_BLUETOOTH,
                HyperDuskKeys.PKG_SETTINGS,
                HyperDuskKeys.PKG_MILINK_SERVICE
            ));
            if (PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET_ISLAND, false)) {
                targets.add(HyperDuskKeys.PKG_SYSTEMUI);
            }
            ScopeRestartDialog.restartSelected(requireContext(), targets);
            return true;
        }

        if (KEY_EXPORT_DIAG.equals(key)) {
            triggerDiagnosticExport();
            return true;
        }

        return super.onPreferenceClick(preference);
    }

    private void triggerDiagnosticExport() {
        Activity activity = getActivity();
        if (activity == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            && ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED) {
            mBtPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT);
            return;
        }
        HeadsetDiagnosticExporter.startInteractiveExport(activity);
    }

    @Override
    protected void bindStatus() {
        Context context = getContext();
        if (context == null) return;

        boolean moduleEnabled = PrefsBridge.getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true);
        boolean featureEnabled = PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET, false);
        boolean heyMelodyInstalled = isPackageInstalled(context, HyperDuskKeys.PKG_HEYTAP_HEADSET);

        // 先展示即时本地状态，再异步向 com.xiaomi.bluetooth 查询实时会话
        String localStateText = !moduleEnabled
            ? "模块总开关已关闭"
            : (featureEnabled ? "已开启（正在同步宿主状态…）" : "未开启（默认关闭）");
        String scopeSummary = buildScopeSummary();
        bindStatusCard("适配状态", localStateText, "作用域与环境", scopeSummary);

        Context appCtx = context.getApplicationContext();
        new Thread(() -> {
            Bundle bundle = HeadsetDiagnosticExporter.queryBluetoothSessionBundle(appCtx);
            String row1Value = resolveProtocolStatus(moduleEnabled, featureEnabled, bundle);
            String row2Value = resolveSessionStatus(bundle, heyMelodyInstalled);
            mMainHandler.post(() -> {
                if (!isAdded()) return;
                bindStatusCard("协议栈与作用域", row1Value, "当前耳机会话", row2Value);
            });
        }, "HyperDusk-OppoStatusBind").start();
    }

    private String buildScopeSummary() {
        Set<String> scopes = ScopeManager.peekNormalizedScopeSync();
        if (scopes == null) {
            return "需勾选小米蓝牙扩展、系统设置与融合设备中心";
        }
        List<String> missing = new ArrayList<>();
        if (!scopes.contains(HyperDuskKeys.PKG_XIAOMI_BLUETOOTH)) missing.add("小米蓝牙");
        if (!scopes.contains(HyperDuskKeys.PKG_SETTINGS)) missing.add("系统设置");
        if (!scopes.contains(HyperDuskKeys.PKG_MILINK_SERVICE)) missing.add("融合设备中心");
        return missing.isEmpty() ? "必需作用域已全部就绪" : "缺少作用域：" + String.join("、", missing);
    }

    private String resolveProtocolStatus(
        boolean moduleEnabled,
        boolean featureEnabled,
        @Nullable Bundle bundle
    ) {
        if (!moduleEnabled) return "模块总开关已关闭";
        String scopeCheck = buildScopeSummary();
        if (scopeCheck.startsWith("缺少作用域")) {
            return scopeCheck;
        }
        if (!featureEnabled) {
            return bundle != null ? "未开启（默认关闭 · 宿主已就绪）" : "未开启（默认关闭）";
        }
        if (bundle == null) {
            return "已开启（等待重启小米蓝牙扩展作用域）";
        }
        int count = bundle.getInt("catalogModelCount", 85);
        return "运行中（内置 " + count + " 款机型 + 动态协议识别）";
    }

    private String resolveSessionStatus(@Nullable Bundle bundle, boolean heyMelodyInstalled) {
        if (bundle != null) {
            String raw = bundle.getString("sessionsJson", "[]");
            try {
                JSONArray arr = new JSONArray(raw);
                if (arr.length() > 0) {
                    JSONObject s = arr.optJSONObject(0);
                    if (s != null) {
                        String name = s.optString("modelName", "OPPO 耳机");
                        String pid = s.optString("productId", "");
                        int l = s.optInt("leftBattery", -1);
                        int r = s.optInt("rightBattery", -1);
                        String bat = (l >= 0 || r >= 0)
                            ? (" · L:" + (l >= 0 ? l + "%" : "--") + " R:" + (r >= 0 ? r + "%" : "--"))
                            : "";
                        return name + (pid.isEmpty() ? "" : " (" + pid + ")") + bat;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return heyMelodyInstalled
            ? "暂无活跃连接（已安装欢律 App，前台自动退避）"
            : "暂无活跃欢律耳机连接";
    }

    private static boolean isPackageInstalled(Context context, String pkg) {
        try {
            context.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
