package com.mcxiaochen.hyperdusk.about;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;
import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.recyclerview.widget.RecyclerView;

import com.mcxiaochen.hyperdusk.Application;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.about.controller.BgEffectController;
import com.mcxiaochen.hyperdusk.about.widget.DeviceInfoCard;
import com.mcxiaochen.hyperdusk.about.widget.VersionCard;
import com.mcxiaochen.hyperdusk.common.base.BasePreferenceFragment;
import com.mcxiaochen.hyperdusk.common.log.AndroidLog;
import com.mcxiaochen.hyperdusk.home.widget.SwitchManager;
import com.mcxiaochen.hyperdusk.home.widget.SwitchView;
import com.mcxiaochen.hyperdusk.ui.HomePageActivity;
import com.mcxiaochen.hyperdusk.ui.Refreshable;
import com.mcxiaochen.hyperdusk.utils.ActionBarUtils;
import com.mcxiaochen.hyperdusk.utils.AppIntents;

import java.lang.reflect.Field;

import fan.appcompat.app.ActionBar;
import fan.core.utils.DisplayUtils;
import fan.device.DeviceUtils;
import fan.internal.utils.ViewUtils;
import fan.os.Build;
import fan.preference.PreferenceFragment;
import fan.springback.view.SpringBackLayout;

public class AboutSettingsFragment extends BasePreferenceFragment
    implements View.OnScrollChangeListener, Preference.OnPreferenceClickListener, Refreshable {

    private static final String DEVELOPER_BLOG = "https://blog.mcxiaochen.top";
    private static final String PROJECT_HOME = "https://github.com/mcxiaochenn/HyperDusk";
    private static final String PROJECT_ISSUES = PROJECT_HOME + "/issues";
    private static final String UPSTREAM = "https://github.com/ReChronoRain/HyperCeiler";

    VersionCard mVersionCardView;
    DeviceInfoCard mDeviceInfoCardView;

    private int scrollValue = 0;
    private boolean isFirst = true;

    private FrameLayout mContentView;
    private View mRootView;
    private View mBgEffectView;
    private BgEffectController mBgEffectController;
    private View mVersionCardClickView;
    private View mGridViewRoot;
    private SpringBackLayout SpringBack;
    private NestedScrollView scrollView;
    private ViewUtils.RelativePadding mViewInitPadding;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    @NonNull
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        if (container != null) {
            updateFragmentView(container);
        }
        if (mRootView == null) {
            mRootView = inflater.inflate(R.layout.about_settings, container, false);

            ViewGroup prefsContainer = mRootView.findViewById(R.id.prefs_container);
            View onCreateView = super.onCreateView(inflater, container, savedInstanceState);
            setOverlayMode();
            prefsContainer.addView(onCreateView);

            setRecyclerViewPadding();

            mGridViewRoot = mRootView.findViewById(R.id.device_params);
            mGridViewRoot.setVisibility(View.GONE);

            mVersionCardClickView = mRootView.findViewById(R.id.version_card_click_view);

            mVersionCardView = mRootView.findViewById(R.id.version_card_view);
            ActionBar actionBar = getAppCompatActionBar();
            mVersionCardView.setCardClickView(mVersionCardClickView, actionBar != null ? actionBar.getActionBarView() : null);

            mDeviceInfoCardView = mRootView.findViewById(R.id.device_info_card_view);

            scrollView = mRootView.findViewById(R.id.scrollview);
            SpringBack = mRootView.findViewById(R.id.springview);

            registerCoordinateScrollView(mRootView);

            scrollView.setOnScrollChangeListener(this);
            SpringBack.setOnScrollChangeListener(this);

            setShaderBackGround();
        }
        return mRootView;
    }

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.prefs_about;
    }

    @Override
    public void initPrefs() {
        bind("pref_about_developer");
        bind("pref_about_project");
        bind("pref_about_issues");
        bind("pref_about_upstream");
        bind("pref_about_license");
        updateStatus();
    }

    private void bind(String key) {
        Preference preference = findPreference(key);
        if (preference != null) {
            preference.setOnPreferenceClickListener(this);
        }
    }

    private void updateStatus() {
        Preference appInfo = findPreference("pref_about_app_info");
        if (appInfo != null) {
            appInfo.setSummary(Application.getFrameworkSummary() + " · 已开启 " + AppInfoFragment.formatActiveFeatures());
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        RecyclerView recyclerView = getListView();
        if (recyclerView != null) {
            recyclerView.setFocusableInTouchMode(false);
        }

        if (getActivity() instanceof HomePageActivity activity) {
            SwitchManager switchManager = activity.getSwitchManager();
            if (switchManager == null) {
                return;
            }
            SwitchView switchView = switchManager.getSwitchView();
            postIfViewAlive(switchView, () -> {
                if (mVersionCardClickView == null || mDeviceInfoCardView == null) {
                    return;
                }
                int[] switchLocation = new int[2];
                int[] versionCardClickLocation = new int[2];

                switchView.getLocationOnScreen(switchLocation);
                int switchTop = switchLocation[1];

                mVersionCardClickView.getLocationOnScreen(versionCardClickLocation);
                int versionCardClickTop = versionCardClickLocation[1];

                int h1 = switchTop - versionCardClickTop;

                postIfViewAlive(mDeviceInfoCardView, () -> {
                    Context context = getSafeContext();
                    if (context == null) {
                        return;
                    }
                    int deviceHeight = mDeviceInfoCardView.getHeight();
                    int nav = context.getResources().getDimensionPixelSize(fan.theme.R.dimen.miuix_theme_content_padding_end);
                    int h = h1 - nav - deviceHeight;
                    if (switchManager.isFloatingStyle()) {
                        h += DisplayUtils.dip2px(context, 4.0f);
                    }
                    if (h >= 700) {
                        ViewGroup.LayoutParams params = mVersionCardClickView.getLayoutParams();
                        params.height = h;
                        mVersionCardClickView.setLayoutParams(params);
                    }
                });
            });
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        initCardView();
        ActionBar actionBar = getAppCompatActionBar();
        if (actionBar != null) {
            actionBar.setTitle(R.string.navigation_about_title);
            if (actionBar.getExpandTitle() != null) {
                actionBar.getExpandTitle().setTitle("");
            }
            actionBar.setExpandState(0);
            actionBar.setResizable(false);
            if (actionBar.getActionBarView() != null) {
                actionBar.getActionBarView().requestFocus();
            }

            if (isFirst && mVersionCardView != null) {
                isFirst = false;
                mVersionCardView.getAboutAnimationController().setActionBarAlpha(actionBar.getTitleView(0));
            }
        }
        if (mHandler != null) {
            startRuntimeShader();
        }
    }

    @Override
    public void onStop() {
        stopRuntimeShader();
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        updateStatus();
        if (mDeviceInfoCardView != null) {
            mDeviceInfoCardView.refreshDeviceInfo();
        }
    }

    @Override
    public void refreshStatus() {
        updateStatus();
        if (mDeviceInfoCardView != null) {
            mDeviceInfoCardView.refreshDeviceInfo();
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        setActionBar();
        startRuntimeShader();
        setRecyclerViewPadding();
    }

    @Override
    public void onContentInsetChanged(Rect rect) {
        super.onContentInsetChanged(rect);
        if (mRootView != null && mViewInitPadding != null) {
            ViewUtils.RelativePadding relativePadding = new ViewUtils.RelativePadding(mViewInitPadding);
            boolean isLayoutRtl = ViewUtils.isLayoutRtl(mRootView);
            relativePadding.start += isLayoutRtl ? rect.right : rect.left;
            relativePadding.end += isLayoutRtl ? rect.left : rect.right;
            relativePadding.bottom = rect.top;
            relativePadding.applyToView(mRootView);
            setRecyclerViewPadding();
        }
    }

    @Override
    public void onExtraPaddingChanged(int extra) {
        super.onExtraPaddingChanged(extra);
        if (mDeviceInfoCardView != null && Build.IS_TABLET) {
            mDeviceInfoCardView.setPaddingRelative(extra, mDeviceInfoCardView.getPaddingTop(), extra, mDeviceInfoCardView.getPaddingBottom());
        }
    }

    public ActionBar getAppCompatActionBar() {
        Fragment parent = getParentFragment();
        if (parent instanceof fan.appcompat.app.Fragment fragment) {
            return fragment.getActionBar();
        }
        return null;
    }

    public static void updateFragmentView(View view) {
        ViewGroup actionBarOverlayLayout = ActionBarUtils.getActionBarOverlayLayout(view);
        if (!Build.IS_TABLET && actionBarOverlayLayout != null) {
            actionBarOverlayLayout.setBackgroundResource(android.R.color.transparent);
        }
    }

    private void setOverlayMode() {
        try {
            Field declaredField = PreferenceFragment.class.getDeclaredField("mIsOverlayMode");
            declaredField.setAccessible(true);
            declaredField.set(this, Boolean.FALSE);
        } catch (Exception e) {
            AndroidLog.e("AboutSettingsFragment", "setOverlayMode failed", e);
        }
    }

    private void setActionBar() {
        ActionBar actionBar = getAppCompatActionBar();
        if (actionBar != null && actionBar.getActionBarView() != null) {
            postIfViewAlive(actionBar.getActionBarView(), () -> {
                if (actionBar.getExpandTitle() != null) {
                    actionBar.getExpandTitle().setTitle("");
                }
                actionBar.setExpandState(0);
                actionBar.setResizable(false);
            });
        }
    }

    public void setRecyclerViewPadding() {
        RecyclerView recyclerView = getListView();
        if (recyclerView != null) {
            View view = (View) recyclerView.getParent();
            if (view instanceof SpringBackLayout) {
                view.setEnabled(false);
                postIfViewAlive(recyclerView, () -> setListViewPadding(recyclerView));
            }
        }
    }

    private void setListViewPadding(RecyclerView recyclerView) {
        if (mGridViewRoot != null && mGridViewRoot.getVisibility() == View.GONE) {
            recyclerView.setPaddingRelative(
                recyclerView.getPaddingStart(),
                (int) (recyclerView.getPaddingTop() * 1.3f),
                recyclerView.getPaddingEnd(),
                (recyclerView.getPaddingBottom() / 3)
                    + recyclerView.getResources().getDimensionPixelOffset(R.dimen.switch_view_height)
                    + recyclerView.getResources().getDimensionPixelOffset(R.dimen.switch_view_margin_bottom)
            );
        } else {
            recyclerView.setPaddingRelative(recyclerView.getPaddingStart(), 0, recyclerView.getPaddingEnd(), 0);
        }
    }

    private void initCardView() {
        ActionBar actionBar = getAppCompatActionBar();
        View titleView = actionBar != null ? actionBar.getTitleView(0) : null;
        View actionBarView = actionBar != null ? actionBar.getActionBarView() : null;
        if (mVersionCardView != null) {
            mVersionCardView.refreshUpdateStatus(titleView, mBgEffectView);
            mVersionCardView.refreshVersionName();
            mVersionCardView.setCardClickView(mVersionCardClickView, actionBarView);
        }
    }

    @Override
    public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
        if (mVersionCardView != null) {
            mVersionCardView.stopLogoAnimation();
            ActionBar actionBar = getAppCompatActionBar();
            View titleView = actionBar != null ? actionBar.getTitleView(0) : null;
            if (v.getId() == R.id.scrollview) {
                scrollValue = scrollY;
                mVersionCardView.setScrollValue(scrollY);
                mVersionCardView.setAnimation(scrollY, titleView, mBgEffectView);
            } else if (v.getId() == R.id.springview && scrollY >= 0) {
                mVersionCardView.setScrollValue(scrollValue + scrollY);
                mVersionCardView.setAnimation(scrollY + scrollValue, titleView, mBgEffectView);
            }
        }
    }

    private void setShaderBackGround() {
        Context context = getSafeContext();
        if (context == null) {
            return;
        }
        mViewInitPadding = new ViewUtils.RelativePadding(
            ViewCompat.getPaddingStart(mRootView),
            mRootView.getPaddingTop(),
            ViewCompat.getPaddingEnd(mRootView),
            mRootView.getPaddingBottom()
        );
        setContentViewPadding();
        if (mBgEffectView == null && mContentView != null) {
            View inflated = LayoutInflater.from(context).inflate(R.layout.app_about_bg, mContentView, false);
            mContentView.addView(inflated, 0);
            mBgEffectView = mContentView.findViewById(R.id.bgEffectView);
            mBgEffectController = new BgEffectController(mBgEffectView);
        }
        startRuntimeShader();
    }

    private void setContentViewPadding() {
        Fragment parent = getParentFragment();
        if (mContentView == null && parent != null) {
            View parentRootView = parent.getView();
            if (parentRootView != null) {
                mContentView = parentRootView.findViewById(R.id.content);
                if (mContentView != null) {
                    mContentView.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                        @NonNull
                        @Override
                        public WindowInsets onApplyWindowInsets(@NonNull View v, @NonNull WindowInsets insets) {
                            v.setPadding(0, 0, 0, 0);
                            return insets;
                        }
                    });
                }
            }
        }
    }

    private void startRuntimeShader() {
        if (mBgEffectView != null && !DeviceUtils.isMiuiLiteRom()) {
            postIfViewAlive(mBgEffectView, () -> {
                Context context = getSafeContext();
                ActionBar actionBar = getAppCompatActionBar();
                if (context == null || actionBar == null || mBgEffectController == null) {
                    return;
                }
                mBgEffectController.start();
                mBgEffectController.setType(context.getApplicationContext(), mBgEffectView, actionBar);
            });
        }
    }

    private void stopRuntimeShader() {
        if (mBgEffectController != null) {
            mBgEffectController.stop();
        }
    }

    @Override
    public boolean onPreferenceClick(@NonNull Preference preference) {
        String key = preference.getKey();
        if (key == null) return false;
        switch (key) {
            case "pref_about_developer":
                return AppIntents.openUrl(requireContext(), DEVELOPER_BLOG);
            case "pref_about_project":
                return AppIntents.openUrl(requireContext(), PROJECT_HOME);
            case "pref_about_issues":
                return AppIntents.openUrl(requireContext(), PROJECT_ISSUES);
            case "pref_about_upstream":
                return AppIntents.openUrl(requireContext(), UPSTREAM);
            case "pref_about_license":
                return AppIntents.openUrl(requireContext(), PROJECT_HOME + "/blob/main/THIRD_PARTY_NOTICES.md");
            default:
                return false;
        }
    }

    @Override
    public void onDestroyView() {
        stopRuntimeShader();
        super.onDestroyView();
        mHandler.removeCallbacksAndMessages(null);
        if (mRootView != null) {
            unregisterCoordinateScrollView(mRootView);
        }
        if (mBgEffectView != null) {
            ViewParent parent = mBgEffectView.getParent();
            if (parent instanceof ViewGroup viewGroup) {
                viewGroup.removeView(mBgEffectView);
            }
        }
        mBgEffectView = null;
        mBgEffectController = null;
        mContentView = null;
        mRootView = null;
    }
}
