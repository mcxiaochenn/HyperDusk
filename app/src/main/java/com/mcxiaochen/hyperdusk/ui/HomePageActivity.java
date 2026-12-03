/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 */
package com.mcxiaochen.hyperdusk.ui;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.fragment.app.Fragment;

import androidx.preference.PreferenceFragmentCompat;
import androidx.viewpager.widget.ViewPagerCompat;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.home.HomePageFragment;
import com.mcxiaochen.hyperdusk.home.SubSettingLauncher;
import com.mcxiaochen.hyperdusk.home.adapter.HomeContentAdapter;
import com.mcxiaochen.hyperdusk.home.widget.NavigationStyle;
import com.mcxiaochen.hyperdusk.home.widget.SwitchManager;
import com.mcxiaochen.hyperdusk.home.widget.SwitchMediator;
import com.mcxiaochen.hyperdusk.settings.SettingsPageFragment;

import fan.appcompat.app.AppCompatActivity;
import fan.preference.PreferenceFragment;
import fan.viewpager.widget.ViewPager;

/** 三标签宿主：主页 / 设置 / 关于，底栏支持标准与悬浮胶囊两种样式。 */
public class HomePageActivity extends AppCompatActivity
    implements PreferenceFragment.OnPreferenceStartFragmentCallback {

    public static final String PREF_FLOAT_NAV = "ui.float_navigation";
    private static final String STATE_CURRENT_PAGE = "home_current_page";

    public ViewPager mViewPager;
    public HomeContentAdapter mContentAdapter;
    public SwitchManager mSwitchManager;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);
        setupNavigation();
        restoreCurrentPage(savedInstanceState);
    }

    private void setupNavigation() {
        mSwitchManager = new SwitchManager(findViewById(R.id.container));
        boolean isFloating = PrefsBridge.getBoolean(PREF_FLOAT_NAV, false);
        mSwitchManager.addSwitchView(R.menu.bottom_nav_menu,
            isFloating ? NavigationStyle.CAPSULE_ICON : NavigationStyle.BOTTOM_LABEL);

        mViewPager = findViewById(R.id.vp_fragments);
        rebuildContentPages();
        new SwitchMediator(mSwitchManager, mViewPager, true).attach();
        mViewPager.addOnPageChangeListener(new ViewPagerCompat.OnPageChangeListener() {
            @Override
            public void onPageScrolled(int position, float positionOffset, int positionOffsetPixels) {
            }

            @Override
            public void onPageSelected(int position) {
                refreshCurrentTab();
            }

            @Override
            public void onPageScrollStateChanged(int state) {
            }
        });
    }

    private void rebuildContentPages() {
        mContentAdapter = new HomeContentAdapter(this);
        mContentAdapter.addFragment(new HomePageFragment());
        mContentAdapter.addFragment(new SettingsPageFragment());
        mContentAdapter.addFragment(new AboutTabFragment());
        mViewPager.setAdapter(mContentAdapter);
        mViewPager.setOffscreenPageLimit(3);
    }

    private void restoreCurrentPage(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState == null || mViewPager == null) return;
        int current = savedInstanceState.getInt(STATE_CURRENT_PAGE, 0);
        mViewPager.setCurrentItem(current, false);
        if (mSwitchManager != null) mSwitchManager.setSelectedPosition(current, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateNavigationStyle(PrefsBridge.getBoolean(PREF_FLOAT_NAV, false));
        Application.addStatusListener(mStatusRefresh);
        refreshCurrentTab();
    }

    /** 允许设置页开关即时刷新底栏形态（标准 ↔ 悬浮胶囊）。 */
    public void updateNavigationStyle(boolean isFloating) {
        if (mSwitchManager != null) {
            mSwitchManager.setFloatingStyle(isFloating);
        }
    }

    @Override
    protected void onPause() {
        Application.removeStatusListener(mStatusRefresh);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mViewPager != null) outState.putInt(STATE_CURRENT_PAGE, mViewPager.getCurrentItem());
    }

    private final Runnable mStatusRefresh = this::refreshCurrentTab;

    private void refreshCurrentTab() {
        if (mViewPager == null || mContentAdapter == null) return;
        Fragment fragment = mContentAdapter.getFragment(mViewPager.getCurrentItem());
        if (fragment == null || !fragment.isAdded()) return;
        if (fragment instanceof Refreshable) ((Refreshable) fragment).refreshStatus();
        else if (fragment instanceof AboutTabFragment) ((AboutTabFragment) fragment).refreshChildStatus();
        else if (fragment instanceof SettingsPageFragment) ((SettingsPageFragment) fragment).refreshChildStatus();
    }

    public SwitchManager getSwitchManager() {
        return mSwitchManager;
    }

    @Override
    public boolean onPreferenceStartFragment(@NonNull PreferenceFragmentCompat caller, @NonNull Preference pref) {
        String fragment = pref.getFragment();
        if (fragment == null || fragment.isEmpty()) return false;
        new SubSettingLauncher(this)
            .setDestination(fragment)
            .setTitleText(pref.getTitle())
            .setIsSecondLayerPage(true)
            .launch();
        return true;
    }
}
