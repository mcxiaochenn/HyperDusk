/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.home.HomePageFragment;

import fan.appcompat.app.Fragment;

/** 主页标签外壳：提供 Miuix 顶栏与标题，内容交给偏好页。 */
public class HomeTabFragment extends Fragment {

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setThemeRes(R.style.NavigatorContentTheme);
    }

    @Override
    public View onInflateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewInflated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewInflated(view, savedInstanceState);
        getActionBar().setTitle("HyperDusk");
        getChildFragmentManager()
            .beginTransaction()
            .replace(R.id.prefs_container, new HomePageFragment())
            .commit();
    }
    public void refreshChildStatus() {
        ChildStatusBridge.refresh(this);
    }
}
