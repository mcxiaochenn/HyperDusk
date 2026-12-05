/*
 * This file is part of HyperCeiler.

 * HyperCeiler is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.

 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.

 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.

 * Copyright (C) 2023-2026 HyperCeiler Contributions
 */
package com.mcxiaochen.hyperdusk.prefs;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.mcxiaochen.hyperdusk.core.R;

import fan.animation.Folme;
import fan.preference.FolmeAnimationController;
import fan.preference.PreferenceStyle;

public class LayoutPreference extends Preference implements FolmeAnimationController, PreferenceStyle {

    private int mLayoutResId;
    private CharSequence mTtitle;
    private CharSequence mSummary;

    private Drawable mBackground;

    private View mRootView;
    private final View.OnClickListener mClickListener = view -> {
        try {
            java.lang.reflect.Method m = Preference.class.getDeclaredMethod("performClick", View.class);
            m.setAccessible(true);
            m.invoke(LayoutPreference.this, view);
        } catch (Exception e) {
            try {
                java.lang.reflect.Method m2 = Preference.class.getMethod("performClick");
                m2.invoke(LayoutPreference.this);
            } catch (Exception ignored) { }
        }
    };

    public LayoutPreference(@NonNull Context context, int layoutResId) {
        this(context, LayoutInflater.from(context).inflate(layoutResId, null, false));
    }

    public LayoutPreference(Context context, View v) {
        super(context);
        setView(v);
    }

    public LayoutPreference(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs, 0);
    }

    public LayoutPreference(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context, attrs, defStyleAttr);
    }

    private void init(Context context, AttributeSet attrs, int defStyleAttr) {
        TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.LayoutPreference, defStyleAttr, 0);
        mLayoutResId = a.getResourceId(R.styleable.LayoutPreference_android_layout, getDefaultLayoutResource());
        if (mLayoutResId == 0) throw new IllegalArgumentException("LayoutPreference requires a layout to be defined");
        mTtitle = a.getText(R.styleable.LayoutPreference_android_title);
        mSummary = a.getText(R.styleable.LayoutPreference_android_summary);
        mBackground = a.getDrawable(R.styleable.LayoutPreference_android_background);
        a.recycle();
        setView(LayoutInflater.from(getContext()).inflate(mLayoutResId, null, false));
    }

    protected int getDefaultLayoutResource() {
        return 0;
    }

    private void setView(View view) {
        setLayoutResource(R.layout.preference_layout_frame);
        mRootView = view;
        setLayoutText(android.R.id.title, mTtitle);
        setLayoutText(android.R.id.summary, mSummary);
        setLayoutBackground(mBackground);
        setShouldDisableView(false);
    }

    private void setLayoutText(int viewId, CharSequence text) {
        TextView textView = findViewById(viewId);
        if (textView != null && !TextUtils.isEmpty(text)) {
            textView.setText(text);
            textView.setVisibility(View.VISIBLE);
        }
    }

    private void setLayoutBackground(Drawable background) {
        FrameLayout containerView = findViewById(R.id.container);
        if (containerView != null && background != null) {
            containerView.setBackground(background);
        }
    }

    public <T extends View> T findViewById(int id) {
        return mRootView.findViewById(id);
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        View itemView = holder.itemView;
        boolean interactive = isSelectable() && isEnabled();
        if (interactive) {
            itemView.setOnClickListener(mClickListener);
        } else {
            Folme.clean(itemView);
            itemView.setOnClickListener(null);
            itemView.setOnTouchListener(null);
            itemView.setPressed(false);
            itemView.setBackgroundColor(Color.TRANSPARENT);
            itemView.setForeground(null);
            itemView.setStateListAnimator(null);
        }
        itemView.setFocusable(interactive);
        itemView.setClickable(interactive);
        CharSequence title = !TextUtils.isEmpty(getTitle()) ? getTitle() : mTtitle;
        CharSequence summary = !TextUtils.isEmpty(getSummary()) ? getSummary() : mSummary;
        setLayoutText(android.R.id.title, title);
        setLayoutText(android.R.id.summary, summary);
        FrameLayout frameLayout = (FrameLayout) itemView;
        frameLayout.removeAllViews();
        ViewGroup viewGroup = (ViewGroup) mRootView.getParent();
        if (viewGroup != null) viewGroup.removeView(mRootView);
        frameLayout.addView(mRootView);
    }

    @Override
    public boolean isTouchAnimationEnable() {
        return isSelectable() && isEnabled();
    }

    @Override
    public boolean isCardStyleEnabled() {
        return false;
    }
}
