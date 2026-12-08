/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.ActionMode;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.home.adapter.HeaderAdapter;
import com.mcxiaochen.hyperdusk.home.adapter.ProxyHeaderViewAdapter;
import com.mcxiaochen.hyperdusk.home.base.BasePreferenceFragment;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.utils.ScopeRestartDialog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import fan.appcompat.app.ActionBar;
import fan.core.utils.MiuiBlurUtils;
import fan.internal.utils.ViewUtils;
import fan.nestedheader.widget.NestedHeaderLayout;
import fan.recyclerview.card.CardItemDecoration;
import fan.recyclerview.widget.RecyclerView;
import fan.theme.token.ContainerToken;
import fan.view.ActionModeAnimationListener;
import fan.view.SearchActionMode;

/** 主页：直接沿用 HyperCeiler HomePageFragment 布局与交互骨架，填入 HyperDusk 功能列表。 */
public class HomePageFragment extends BasePreferenceFragment implements Refreshable {

    public static final String TAG = "HomePageFragment";

    private volatile boolean isClicking = false;
    private volatile boolean mIsInActionMode;
    private volatile boolean mIsScrollEnableForListView = true;

    private View mAnchorView;
    private NestedHeaderLayout mNestedHeaderLayout;
    private RecyclerView mListView;
    private RecyclerView mSearchResultListView;
    private LinearLayout mSearchResultLinearLayout;
    private View mSearchListLayout;
    private View mSearchLoadingView;

    private EditText mSearchInput;
    private String mSearchText = "";

    private HeaderAdapter mHeaderAdapter;
    private ProxyHeaderViewAdapter mProxyAdapter;
    private HomeHeaderAdapter mSearchHeaderAdapter;
    private ProxyHeaderViewAdapter mSearchProxyAdapter;

    private final TextWatcher mTextWatcher = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            mSearchText = s == null ? "" : s.toString().trim();
            updateSearchViews();
        }

        @Override
        public void afterTextChanged(Editable s) {
        }
    };

    private final SearchActionMode.Callback mSearchCallback = new SearchActionMode.Callback() {
        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            return false;
        }

        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            if (getSwitchManager() != null) {
                getSwitchManager().hide();
            }
            SearchActionMode searchActionMode = getSearchActionMode((SearchActionMode) mode);
            searchActionMode.setSearchMaskAlwaysHidden(true);
            searchActionMode.setAnchorView(mAnchorView);
            searchActionMode.setAnimateView(mListView);
            searchActionMode.setResultView(mSearchResultLinearLayout);
            searchActionMode.setAnchorApplyExtraPaddingByUser(true);

            mSearchInput = searchActionMode.getSearchInput();
            mSearchInput.addTextChangedListener(mTextWatcher);
            return true;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode) {
            if (getSwitchManager() != null) {
                getSwitchManager().show();
            }
            mIsInActionMode = false;
            if (mSearchInput != null) {
                mSearchInput.removeTextChangedListener(mTextWatcher);
                mSearchInput = null;
            }
            if (mSearchResultListView != null) {
                mSearchResultListView.stopScroll();
                mSearchResultListView.setVisibility(View.GONE);
            }
            if (mSearchLoadingView != null) {
                mSearchLoadingView.setVisibility(View.GONE);
            }
            if (mSearchListLayout != null) {
                mSearchListLayout.setVisibility(View.GONE);
            }
            if (mListView != null) {
                mListView.setVisibility(View.VISIBLE);
            }
            mSearchText = "";
            filterSearchHeaders("");
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            mIsInActionMode = true;
            return false;
        }
    };

    @NonNull
    private SearchActionMode getSearchActionMode(SearchActionMode mode) {
        mode.addAnimationListener(new ActionModeAnimationListener() {
            @Override
            public void onStart(boolean z) {
                mIsScrollEnableForListView = false;
            }

            @Override
            public void onUpdate(boolean z, float f) {
            }

            @Override
            public void onStop(boolean z) {
                mIsScrollEnableForListView = !z;
                isClicking = false;
                if (z) {
                    updateSearchViews();
                }
            }
        });
        return mode;
    }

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
        View v = inflater.inflate(R.layout.home_settings, container, false);
        mSearchResultLinearLayout = v.findViewById(R.id.search_result_ll);
        mListView = v.findViewById(R.id.scroll_headers);
        mListView.setFocusable(true);
        mListView.setFocusableInTouchMode(true);
        mListView.setItemAnimator(null);
        mListView.setHasFixedSize(true);

        mSearchResultListView = v.findViewById(R.id.search_result);
        mSearchResultListView.setFocusable(true);
        mSearchResultListView.setFocusableInTouchMode(true);
        mSearchResultListView.setItemAnimator(null);
        mSearchLoadingView = v.findViewById(R.id.search_loading);
        mSearchListLayout = v.findViewById(R.id.search_history);
        if (mSearchListLayout != null) {
            mSearchListLayout.setVisibility(View.GONE);
        }
        return v;
    }

    @Override
    public void onViewInflated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewInflated(view, savedInstanceState);
        ActionBar actionBar = getActionBar();
        if (actionBar != null) {
            actionBar.setTitle(com.mcxiaochen.hyperdusk.core.R.string.app_name);
        }
        setExtraHorizontalPaddingEnable(true);
        mNestedHeaderLayout = view.findViewById(R.id.nestedheaderlayout);
        if (mNestedHeaderLayout != null) {
            registerCoordinateScrollView(mNestedHeaderLayout);
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        mAnchorView = view.findViewById(R.id.header_view);
        if (mAnchorView != null) {
            mAnchorView.setOnClickListener(v -> {
                if (isClicking || mIsInActionMode) return;
                isClicking = true;
                if (mListView != null) {
                    mListView.setVisibility(View.GONE);
                }
                startActionMode(mSearchCallback);
            });
            TextView textView = mAnchorView.findViewById(android.R.id.input);
            if (textView != null) {
                textView.setHint(com.mcxiaochen.hyperdusk.core.R.string.search);
            }
            syncSearchStubWidthWithCards();
        }

        mNestedHeaderLayout = view.findViewById(R.id.nestedheaderlayout);
        Context context = getSafeContext();
        if (mNestedHeaderLayout != null) {
            boolean effectEnabled = context != null && MiuiBlurUtils.isEffectEnable(context);
            mNestedHeaderLayout.setOverlayMode(effectEnabled);
            mNestedHeaderLayout.setEnableBlur(effectEnabled);
        }
    }

    private void updateSearchViews() {
        if (!mIsInActionMode) {
            return;
        }
        if (mSearchListLayout != null) {
            mSearchListLayout.setVisibility(View.GONE);
        }
        if (mSearchResultListView != null) {
            mSearchResultListView.setVisibility(View.VISIBLE);
        }
        if (mListView != null) {
            mListView.setVisibility(View.GONE);
        }
        filterSearchHeaders(mSearchText);
    }

    private void filterSearchHeaders(String queryText) {
        if (mSearchHeaderAdapter == null || mSearchProxyAdapter == null || mHeaders == null) {
            return;
        }
        String query = queryText == null ? "" : queryText.toLowerCase(Locale.ROOT);
        List<Header> filtered = new ArrayList<>();
        for (Header header : mHeaders) {
            if (TextUtils.isEmpty(query)) {
                filtered.add(header);
                continue;
            }
            CharSequence title = header.title != null ? header.title : header.getTitle(getResources());
            CharSequence summary = header.summary != null ? header.summary : header.getSummary(getResources());
            if ((title != null && title.toString().toLowerCase(Locale.ROOT).contains(query))
                || (summary != null && summary.toString().toLowerCase(Locale.ROOT).contains(query))) {
                filtered.add(header);
            }
        }
        mSearchHeaderAdapter.getHeaders().clear();
        mSearchHeaderAdapter.getHeaders().addAll(filtered);
        mSearchProxyAdapter.notifyDataSetChanged();
        mSearchProxyAdapter.updateGroupInfo();
    }

    @Override
    public void buildAdapter() {
        super.buildAdapter();
        Context context = getSafeContext();
        if (context == null || mListView == null || mSearchResultListView == null || mHeaders == null) {
            return;
        }

        mHeaderAdapter = new HomeHeaderAdapter(this, new ArrayList<>(mHeaders));
        mHeaderAdapter.setHasStableIds(true);
        mProxyAdapter = new ProxyHeaderViewAdapter(mHeaderAdapter);

        LinearLayoutManager manager = new LinearLayoutManager(context) {
            @Override
            public boolean canScrollVertically() {
                return mIsScrollEnableForListView && super.canScrollVertically();
            }
        };
        manager.setOrientation(LinearLayoutManager.VERTICAL);

        mListView.setLayoutManager(manager);
        mListView.setAdapter(mProxyAdapter);
        if (mListView.getItemDecorationCount() == 0) {
            CardItemDecoration decoration = new CardItemDecoration(context);
            decoration.setCardMarginTop(context.getResources().getDimensionPixelSize(R.dimen.settings_banner_ly_padding_top_and_bottom));
            mListView.addItemDecoration(decoration);
        }
        mProxyAdapter.updateGroupInfo();

        mSearchHeaderAdapter = new HomeHeaderAdapter(this, new ArrayList<>(mHeaders));
        mSearchHeaderAdapter.setHasStableIds(true);
        mSearchProxyAdapter = new ProxyHeaderViewAdapter(mSearchHeaderAdapter);

        if (!mIsInActionMode) {
            mSearchResultListView.setVisibility(View.GONE);
        }
        LinearLayoutManager searchLayoutManager = new LinearLayoutManager(context);
        searchLayoutManager.setOrientation(LinearLayoutManager.VERTICAL);
        mSearchResultListView.setLayoutManager(searchLayoutManager);
        mSearchResultListView.setAdapter(mSearchProxyAdapter);
        if (mSearchResultListView.getItemDecorationCount() == 0) {
            CardItemDecoration searchDecoration = new CardItemDecoration(context);
            searchDecoration.setCardMarginTop(context.getResources().getDimensionPixelSize(R.dimen.settings_banner_ly_padding_top_and_bottom));
            mSearchResultListView.addItemDecoration(searchDecoration);
        }
        mSearchProxyAdapter.updateGroupInfo();
    }

    @Override
    public boolean onCreateOptionsMenu(@NonNull Menu menu) {
        Activity activity = getActivity();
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
            if (context != null) {
                ScopeRestartDialog.show(context);
            }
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
        if (mSearchProxyAdapter != null && isFragmentContextAvailable()) {
            mSearchProxyAdapter.notifyDataSetChanged();
            mSearchProxyAdapter.updateGroupInfo();
        }
    }

    @Override
    public void onContentInsetChanged(Rect rect) {
        super.onContentInsetChanged(rect);
        if (mListView != null) {
            ViewUtils.RelativePadding relativePadding = new ViewUtils.RelativePadding(mListView);
            boolean isLayoutRtl = ViewUtils.isLayoutRtl(mListView);
            relativePadding.start += isLayoutRtl ? rect.right : rect.left;
            relativePadding.end += isLayoutRtl ? rect.left : rect.right;
            relativePadding.bottom = rect.top;
            relativePadding.applyToView(mListView);
        }
        if (mSearchResultLinearLayout != null) {
            mSearchResultLinearLayout.setPadding(
                mSearchResultLinearLayout.getPaddingLeft(),
                rect.top,
                mSearchResultLinearLayout.getPaddingRight(),
                mSearchResultLinearLayout.getPaddingBottom()
            );
        }
    }

    private int mCurrentCardMargin = -1;

    @Override
    public void onExtraPaddingChanged(int extraHorizontalPadding) {
        super.onExtraPaddingChanged(extraHorizontalPadding);
        int margin = (int) (extraHorizontalPadding + (ContainerToken.PADDING_BASE_DP * 3 * getResources().getDisplayMetrics().density));
        mCurrentCardMargin = margin;
        setExtraPadding(mListView, margin);
        setExtraPadding(mSearchResultListView, margin);
        syncSearchStubWidthWithCards();
        if (mSearchListLayout != null) {
            mSearchListLayout.setPaddingRelative(margin, mSearchListLayout.getPaddingTop(), margin, mSearchListLayout.getPaddingBottom());
        }
    }

    /**
     * 校准首页搜索栏与下方菜单卡片的左右边缘宽度：
     * MIUIX search_mode_stub 内部存在 4dp（PADDING_BASE_DP）附加内边距/外边距，
     * 扣减该固有缩进后使搜索栏与 CardItemDecoration 卡片实现严格等宽。
     */
    private void syncSearchStubWidthWithCards() {
        if (mAnchorView == null) return;
        int cardMargin = mCurrentCardMargin >= 0
            ? mCurrentCardMargin
            : (int) (ContainerToken.PADDING_BASE_DP * 3 * getResources().getDisplayMetrics().density);
        FrameLayout frameLayout = mAnchorView.findViewById(fan.appcompat.R.id.search_mode_stub);
        if (frameLayout == null) return;

        View inputArea = frameLayout.findViewById(android.R.id.inputArea);
        int extraInset = mAnchorView.getPaddingStart();
        if (inputArea != null && inputArea.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
            extraInset += mlp.getMarginStart();
        }
        if (extraInset == 0 && inputArea != null && inputArea.getLeft() > frameLayout.getPaddingLeft()) {
            extraInset = inputArea.getLeft() - frameLayout.getPaddingLeft();
        }
        if (extraInset == 0) {
            extraInset = Math.round(ContainerToken.PADDING_BASE_DP * getResources().getDisplayMetrics().density);
        }
        int stubPadding = Math.max(0, cardMargin - extraInset);
        if (frameLayout.getPaddingStart() != stubPadding || frameLayout.getPaddingEnd() != stubPadding) {
            frameLayout.setPaddingRelative(stubPadding, frameLayout.getPaddingTop(), stubPadding, frameLayout.getPaddingBottom());
        }
    }

    private void setExtraPadding(RecyclerView recyclerView, int margin) {
        if (recyclerView == null || recyclerView.getItemDecorationCount() == 0) {
            return;
        }
        RecyclerView.ItemDecoration itemDecoration = recyclerView.getItemDecorationAt(0);
        if (itemDecoration instanceof CardItemDecoration cardItemDecoration) {
            cardItemDecoration.setCardMarginStart(margin);
            cardItemDecoration.setCardMarginEnd(margin);
            if (recyclerView.getAdapter() != null) {
                recyclerView.getAdapter().notifyDataSetChanged();
            }
        }
    }
}
