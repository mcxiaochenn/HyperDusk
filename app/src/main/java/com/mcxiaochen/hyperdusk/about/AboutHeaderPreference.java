/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.about;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.R;

/** 关于页顶部：图标 + 名称 + 副标题 + 版本。 */
public class AboutHeaderPreference extends Preference {

    public AboutHeaderPreference(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AboutHeaderPreference(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setLayoutResource(R.layout.pref_about_header);
        setSelectable(false);
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        TextView version = holder.itemView.findViewById(R.id.about_version);
        if (version != null) {
            version.setText("v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.GIT_HASH + ")");
        }
    }
}
