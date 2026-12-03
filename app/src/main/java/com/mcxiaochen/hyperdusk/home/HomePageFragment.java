/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home;

import android.view.ActionMode;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import java.util.ArrayList;
import java.util.List;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.home.adapter.HeaderAdapter;
import com.mcxiaochen.hyperdusk.home.adapter.ProxyHeaderViewAdapter;
import com.mcxiaochen.hyperdusk.home.base.BasePreferenceFragment;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.utils.ScopeRestartDialog;

import fan.appcompat.app.ActionBar;
import fan.nestedheader.widget.NestedHeaderLayout;
import fan.view.SearchActionMode;
import fan.recyclerview.card.CardItemDecoration;
import fan.recyclerview.widget.RecyclerView;

/** 主页：HyperCeiler 风格的 header 卡片列表（系统设置 / 主题商店）。 */
public class HomePageFragment extends BasePreferenceFragment implements Refreshable {

    public static final String TAG = "HomePageFragment";

    private RecyclerView mListView;
    private HeaderAdapter mHeaderAdapter;
    private ProxyHeaderViewAdapter mProxyAdapter;
    private NestedHeaderLayout mNestedHeaderLayout;
    private View mAnchorView;
    private boolean mIsInActionMode;
    private String mSearchQuery = "";

    private final TextWatcher mTextWatcher = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            mSearchQuery = s == null ? "" : s.toString().trim();
            applyFilter();
        }

        @Override
        public void afterTextChanged(Editable s) {
        }
    };

    private final SearchActionMode.Callback mSearchCallback = new SearchActionMode.Callback() {
        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            mIsInActionMode = true;
            if (getSwitchManager() != null) getSwitchManager().hide();
            SearchActionMode searchActionMode = (SearchActionMode) mode;
            searchActionMode.setSearchMaskAlwaysHidden(true);
            searchActionMode.setAnchorView(mAnchorView);
            searchActionMode.setAnimateView(mListView);
            searchActionMode.setAnchorApplyExtraPaddingByUser(true);
            EditText input = searchActionMode.getSearchInput();
            mSearchCallbackInput = input;
            input.addTextChangedListener(mTextWatcher);
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            return false;
        }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode) {
            mIsInActionMode = false;
            if (getSwitchManager() != null) getSwitchManager().show();
            mSearchQuery = "";
            if (mSearchCallbackInput != null) {
                mSearchCallbackInput.removeTextChangedListener(mTextWatcher);
                mSearchCallbackInput = null;
            }
            applyFilter();
        }
    };

    private EditText mSearchCallbackInput;

    public static int getHomeHeadersResourceId() {
        return R.xml.settings_header;
    }

    @Override
    protected int getHeadersResourceId() {
        return getHomeHeadersResourceId();
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setThemeRes(R.style.HomeNavigatorContentTheme);
        setHasOptionsMenu(true);
    }

    @Override
    public View onInflateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.home_headers, container, false);
        mListView = view.findViewById(R.id.scroll_headers);
        mListView.setFocusable(true);
        mListView.setFocusableInTouchMode(true);
        mListView.setItemAnimator(null);
        mListView.setHasFixedSize(true);
        return view;
    }

    @Override
    public void onViewInflated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewInflated(view, savedInstanceState);
        ActionBar actionBar = getActionBar();
        if (actionBar != null) {
            actionBar.setTitle("HyperDusk");
        }
        setExtraHorizontalPaddingEnable(true);
        mNestedHeaderLayout = view.findViewById(R.id.nestedheaderlayout);
        if (mNestedHeaderLayout != null) registerCoordinateScrollView(mNestedHeaderLayout);
        mAnchorView = view.findViewById(R.id.header_view);
        if (mAnchorView != null) {
            mAnchorView.setOnClickListener(v -> {
                if (mIsInActionMode) return;
                if (getActivity() != null) {
                    mSearchCallbackInput = null;
                    startActionMode(mSearchCallback);
                }
            });
        }
    }

    @Override
    public boolean onCreateOptionsMenu(@NonNull Menu menu) {
        android.app.Activity activity = getActivity();
        if (activity != null) {
            activity.getMenuInflater().inflate(R.menu.home_menu, menu);
            return true;
        }
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.quick_restart) {
            Context context = getSafeContext();
            if (context != null) ScopeRestartDialog.show(context);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshStatus();
    }

    @Override
    public void refreshStatus() {
        if (mProxyAdapter != null && isFragmentContextAvailable()) {
            mProxyAdapter.notifyDataSetChanged();
            mProxyAdapter.updateGroupInfo();
        }
    }

    @Override
    public void buildAdapter() {
        super.buildAdapter();
        Context context = getSafeContext();
        if (context == null || mListView == null || mHeaders == null) return;

        mHeaderAdapter = new HomeHeaderAdapter(this, new ArrayList<>(mHeaders));
        mHeaderAdapter.setHasStableIds(true);
        mProxyAdapter = new ProxyHeaderViewAdapter(mHeaderAdapter);

        LinearLayoutManager manager = new LinearLayoutManager(context);
        manager.setOrientation(LinearLayoutManager.VERTICAL);
        mListView.setLayoutManager(manager);
        mListView.setAdapter(mProxyAdapter);
        if (mListView.getItemDecorationCount() == 0) {
            CardItemDecoration decoration = new CardItemDecoration(context);
            decoration.setCardMarginTop(context.getResources().getDimensionPixelSize(R.dimen.settings_banner_ly_padding_top_and_bottom));
            mListView.addItemDecoration(decoration);
        }
        mProxyAdapter.updateGroupInfo();
    }

    @Override
    public void updateHeaderList(java.util.List<Header> headers) {
        super.updateHeaderList(headers);
    }

    /** 供搜索过滤结果刷新列表。 */
    public void showHeaders(java.util.List<Header> headers) {
        if (mHeaderAdapter == null || mProxyAdapter == null) return;
        mHeaderAdapter.getHeaders().clear();
        mHeaderAdapter.getHeaders().addAll(headers);
        mProxyAdapter.notifyDataSetChanged();
        mProxyAdapter.updateGroupInfo();
    }

    public java.util.List<Header> currentHeaders() {
        return mHeaders;
    }

    private void applyFilter() {
        if (mHeaderAdapter == null || mHeaders == null) return;
        List<Header> filtered = new java.util.ArrayList<>();
        String query = mSearchQuery == null ? "" : mSearchQuery.toLowerCase(java.util.Locale.ROOT);
        for (Header header : mHeaders) {
            if (query.isEmpty()) {
                filtered.add(header);
                continue;
            }
            CharSequence title = header.title != null ? header.title : header.getTitle(getResources());
            CharSequence summary = header.summary != null ? header.summary : header.getSummary(getResources());
            if ((title != null && title.toString().toLowerCase(java.util.Locale.ROOT).contains(query))
                || (summary != null && summary.toString().toLowerCase(java.util.Locale.ROOT).contains(query))) {
                filtered.add(header);
            }
        }
        showHeaders(filtered);
    }
}
