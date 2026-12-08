/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home;

import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.home.adapter.HeaderAdapter;
import com.mcxiaochen.hyperdusk.home.base.BasePreferenceFragment;

import java.util.List;

/** 主页卡片：在标题右侧补上各分类的开启数量。 */
public class HomeHeaderAdapter extends HeaderAdapter {

    public HomeHeaderAdapter(BasePreferenceFragment fragment, List<Header> headers) {
        super(fragment, headers);
    }

    @Override
    public void onBindViewHolder(@NonNull HeaderViewHolder holder, int position) {
        super.onBindViewHolder(holder, position);
        TextView value = holder.value;
        if (value == null) return;
        Header header = getItem(position);
        if (header == null || header.id == 0) {
            value.setVisibility(View.GONE);
            return;
        }
        String text = null;
        if (header.id == R.id.system_framework) {
            text = activeCount(HyperDuskKeys.FEATURE_VOLUME_UP_DOUBLE_CLICK, HyperDuskKeys.FEATURE_BACK_TAP_TORCH) + "/2 已开启";
        } else if (header.id == R.id.various_theme) {
            text = PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_THEME_IMPORT, true) ? "已开启" : "已关闭";
        } else if (header.id == R.id.various_mod) {
            boolean moduleEnabled = PrefsBridge.getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true);
            boolean oppoEnabled = PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET, false);
            text = ((moduleEnabled && oppoEnabled) ? 1 : 0) + "/1 已开启";
        } else if (header.id == R.id.mod_oppo_headset) {
            boolean moduleEnabled = PrefsBridge.getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true);
            boolean oppoEnabled = PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET, false);
            text = (moduleEnabled && oppoEnabled) ? "已开启" : "已关闭";
        }
        if (text == null) {
            value.setVisibility(View.GONE);
        } else {
            value.setVisibility(View.VISIBLE);
            value.setText(text);
        }
    }

    private int activeCount(String... keys) {
        int count = 0;
        boolean moduleEnabled = PrefsBridge.getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true);
        for (String key : keys) {
            if (moduleEnabled && PrefsBridge.getBoolean(key, true)) count++;
        }
        return count;
    }
}
