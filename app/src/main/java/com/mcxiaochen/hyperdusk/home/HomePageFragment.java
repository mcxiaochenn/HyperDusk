/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.home.adapter.HeaderAdapter;
import com.mcxiaochen.hyperdusk.home.adapter.ProxyHeaderViewAdapter;
import com.mcxiaochen.hyperdusk.home.base.BasePreferenceFragment;

import fan.nestedheader.widget.NestedHeaderLayout;
import fan.recyclerview.card.CardItemDecoration;
import fan.recyclerview.widget.RecyclerView;

/** 主页：HyperCeiler 风格的 header 卡片列表（系统设置 / 主题商店）。 */
public class HomePageFragment extends BasePreferenceFragment {

    public static final String TAG = "HomePageFragment";

    private RecyclerView mListView;
    private HeaderAdapter mHeaderAdapter;
    private ProxyHeaderViewAdapter mProxyAdapter;
    private NestedHeaderLayout mNestedHeaderLayout;

    public static int getHomeHeadersResourceId() {
        return R.xml.settings_header;
    }

    @Override
    protected int getHeadersResourceId() {
        return getHomeHeadersResourceId();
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
        getActionBar().setTitle("HyperDusk");
        setExtraHorizontalPaddingEnable(true);
        mNestedHeaderLayout = view.findViewById(R.id.nestedheaderlayout);
        if (mNestedHeaderLayout != null) registerCoordinateScrollView(mNestedHeaderLayout);
    }

    @Override
    public void buildAdapter() {
        super.buildAdapter();
        Context context = getSafeContext();
        if (context == null || mListView == null || mHeaders == null) return;

        mHeaderAdapter = new HeaderAdapter(this, mHeaders);
        mHeaderAdapter.setHasStableIds(true);
        mProxyAdapter = new ProxyHeaderViewAdapter(mHeaderAdapter);

        LinearLayoutManager manager = new LinearLayoutManager(context);
        manager.setOrientation(LinearLayoutManager.VERTICAL);
        mListView.setLayoutManager(manager);
        mListView.setAdapter(mProxyAdapter);
        if (mListView.getItemDecorationCount() == 0) {
            CardItemDecoration decoration = new CardItemDecoration(requireActivity());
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
        if (mHeaderAdapter == null) return;
        mHeaderAdapter.getHeaders().clear();
        mHeaderAdapter.getHeaders().addAll(headers);
        mHeaderAdapter.notifyDataSetChanged();
    }

    public java.util.List<Header> currentHeaders() {
        return mHeaders;
    }
}
