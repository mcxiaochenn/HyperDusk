/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.prefs;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.core.R;

/** 只读说明文本组件：用于展示分组底部或区块说明，不占用设置行且不响应任何触摸高亮。 */
public class NotePreference extends LayoutPreference {

    public NotePreference(@NonNull Context context) {
        super(context, R.layout.preference_note);
        enforceNonInteractive();
    }

    public NotePreference(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        enforceNonInteractive();
    }

    public NotePreference(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        enforceNonInteractive();
    }

    private void enforceNonInteractive() {
        setSelectable(false);
        setEnabled(false);
        setPersistent(false);
    }

    @Override
    protected int getDefaultLayoutResource() {
        return R.layout.preference_note;
    }

    @Override
    public boolean isTouchAnimationEnable() {
        return false;
    }
}
