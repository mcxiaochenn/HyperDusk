/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.dashboard.SettingsPreferenceFragment;
import com.mcxiaochen.hyperdusk.prefs.LayoutPreference;
import com.mcxiaochen.hyperdusk.utils.AppIntents;

/** 三级功能页基类：开关 + 只读状态卡 + 跳转系统设置 + 说明注脚。 */
public abstract class BaseFeatureFragment extends SettingsPreferenceFragment
    implements Preference.OnPreferenceClickListener {

    protected abstract String openTarget();

    @Override
    public void initPrefs() {
        Preference open = findPreference("pref_open_settings");
        if (open != null) open.setOnPreferenceClickListener(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        bindStatus();
    }

    @Override
    public boolean onPreferenceClick(Preference preference) {
        if ("pref_open_settings".equals(preference.getKey())) {
            if (!AppIntents.openSettings(requireContext(), openTarget()) && isAdded()) {
                Toast.makeText(requireContext(), "无法打开目标页面，请检查对应系统应用是否可用", Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return false;
    }

    protected abstract void bindStatus();

    /** 绑定只读状态卡片（支持 1 行或 2 行键值状态）。 */
    protected void bindStatusCard(
        @NonNull String label1,
        @NonNull String value1,
        @Nullable String label2,
        @Nullable String value2
    ) {
        LayoutPreference card = findPreference("pref_status_card");
        if (card == null) return;

        setCardText(card, R.id.feature_status_label_1, label1);
        setCardText(card, R.id.feature_status_value_1, value1);

        View row2 = card.findViewById(R.id.feature_status_row_2);
        if (row2 != null) {
            boolean showSecondRow = label2 != null && value2 != null;
            row2.setVisibility(showSecondRow ? View.VISIBLE : View.GONE);
            if (showSecondRow) {
                setCardText(card, R.id.feature_status_label_2, label2);
                setCardText(card, R.id.feature_status_value_2, value2);
            }
        }
    }

    private void setCardText(@NonNull LayoutPreference card, int viewId, @NonNull String text) {
        TextView textView = card.findViewById(viewId);
        if (textView != null) {
            textView.setText(text);
        }
    }
}
