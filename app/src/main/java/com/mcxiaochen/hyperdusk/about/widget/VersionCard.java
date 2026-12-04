package com.mcxiaochen.hyperdusk.about.widget;

import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.about.controller.AboutAnimationController;
import com.mcxiaochen.hyperdusk.common.log.AndroidLog;
import com.mcxiaochen.hyperdusk.common.view.CubicEaseOutInterpolater;
import com.mcxiaochen.hyperdusk.utils.AppIntents;
import com.mcxiaochen.hyperdusk.utils.SettingsFeatures;

import fan.appcompat.app.AlertDialog;
import fan.cardview.HyperCardView;
import fan.core.utils.DisplayUtils;
import fan.core.utils.MiuiBlurUtils;
import fan.device.DeviceUtils;
import fan.internal.utils.ViewUtils;

public class VersionCard extends FrameLayout implements View.OnClickListener {

    private static final String RELEASES_URL = "https://github.com/mcxiaochenn/HyperDusk/releases";

    private View mActionBar;
    private View mCardClickView;
    private AnimatorSet mAnimatorSet;
    private View mBgEffectView;
    private DecelerateInterpolator mDecelerateInterpolator;

    private View mIconView;
    private ImageView mIconImageView;
    private ImageView mTextIconImageView;

    private CubicEaseOutInterpolater mInterpolater;
    private boolean mNeedStartAnim = true;
    private final boolean mNeedUpdate = true;
    ViewGroup mRootView;
    private HyperCardView mUpdateText;
    private ViewGroup mVersionLayout;
    private TextView mVersionNameText;
    private int mModeValue = 0;
    public AboutAnimationController mAboutAnimationController;
    private int mScrollValue = 0;
    private String mVersionName;

    public VersionCard(@NonNull Context context) {
        super(context);
        initView();
    }

    public VersionCard(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        initView();
    }

    private void initView() {
        mRootView = (ViewGroup) LayoutInflater.from(getContext()).inflate(R.layout.app_version_card, this, true);

        mIconView = findViewById(R.id.app_logo);
        mIconImageView = findViewById(R.id.app_logo_view);
        mTextIconImageView = findViewById(R.id.app_text_logo_view);
        mVersionNameText = findViewById(R.id.app_version_text);
        mVersionLayout = findViewById(R.id.version_layout);

        refreshVersionName();

        mUpdateText = findViewById(R.id.update_hint_text);
        int padding = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 4.0f, getResources().getDisplayMetrics()));
        mUpdateText.setContentPadding(padding, padding, padding, padding);

        mAnimatorSet = new AnimatorSet();
        mInterpolater = new CubicEaseOutInterpolater();
        mDecelerateInterpolator = new DecelerateInterpolator();

        mUpdateText.setOnClickListener(this);
        mUpdateText.setClickable(true);
        applyUpdateButtonVisibility();

        mAboutAnimationController = new AboutAnimationController(getContext(), mNeedUpdate);

        setLogoBlur();
    }

    public AboutAnimationController getAboutAnimationController() {
        return mAboutAnimationController;
    }

    private void applyUpdateButtonVisibility() {
        if (mNeedUpdate) {
            mUpdateText.setVisibility(View.VISIBLE);
        } else {
            mUpdateText.setVisibility(View.GONE);
            mUpdateText.setClickable(false);
        }
    }

    public void refreshVersionName() {
        mVersionName = "v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.GIT_HASH + ")";
        if (!TextUtils.isEmpty(mVersionName) && mVersionNameText != null) {
            mVersionNameText.setText(mVersionName);
        }
    }

    public void refreshUpdateStatus(View actionBar, View bgEffectView) {
        mActionBar = actionBar;
        mBgEffectView = bgEffectView;
    }

    @Override
    public void onClick(View v) {
        showCheckUpdateDialog();
    }

    private void showCheckUpdateDialog() {
        Context context = getContext();
        if (context == null) {
            return;
        }
        new AlertDialog.Builder(context)
            .setTitle("检查更新")
            .setMessage("当前版本：v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.GIT_HASH + ")\n\n应用内检查更新功能将在下一轮版本中接入，目前可前往 GitHub Releases 查看最新发布。")
            .setPositiveButton("前往 Releases", (dialog, which) -> AppIntents.openUrl(context, RELEASES_URL))
            .setNegativeButton("关闭", null)
            .show();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        performLogoAnimation(true);
    }

    public void performLogoAnimation(boolean z) {
        if (mNeedStartAnim && mNeedUpdate) {
            mUpdateText.setAccessibilityTraversalBefore(R.id.version_card_click_view);
            if (mActionBar != null) {
                mActionBar.setAccessibilityTraversalBefore(R.id.update_hint_text);
            }
            mNeedStartAnim = false;
            AnimatorSet animatorSet = new AnimatorSet();
            if (mScrollValue == 0) {
                if (z) {
                    animatorSet.playTogether(
                        ObjectAnimator.ofFloat(mIconView, "alpha", 0.0f, 1.0f),
                        ObjectAnimator.ofFloat(mVersionLayout, "alpha", 0.0f, 1.0f),
                        ObjectAnimator.ofFloat(mUpdateText, "alpha", 0.0f, AboutAnimationController.getUpdateButtonMaxAlpha())
                    );
                } else {
                    animatorSet.playTogether(
                        ObjectAnimator.ofFloat(mUpdateText, "alpha", 0.0f, AboutAnimationController.getUpdateButtonMaxAlpha())
                    );
                }
            }
            animatorSet.setDuration(800L);
            animatorSet.setInterpolator(mDecelerateInterpolator);
            float translationY = SettingsFeatures.isSplitTabletDevice()
                ? DisplayUtils.dip2px(getContext(), -27.0f)
                : DisplayUtils.dip2px(getContext(), -30.0f);
            Animator[] animators = new Animator[3];
            animators[0] = ObjectAnimator.ofFloat(mIconView, "translationY", translationY);
            animators[1] = ObjectAnimator.ofFloat(mVersionLayout, "translationY", translationY);
            animators[2] = animatorSet;
            mAnimatorSet.playTogether(animators);
            mAnimatorSet.setDuration(1000L);
            mAnimatorSet.setInterpolator(mInterpolater);
            mAnimatorSet.setStartDelay(100L);
            mAnimatorSet.start();
            mUpdateText.setClickable(true);
            mUpdateText.setOnClickListener(this);
        }
    }

    private void setLogoBlur() {
        int logoView = R.drawable.ic_hyperdusk_logo;
        int logoLiteView = R.drawable.ic_hyperdusk_logo_lite;
        int textView = R.drawable.ic_hyperdusk_text_logo;
        int textViewLite = R.drawable.ic_hyperdusk_text_logo_lite;
        if (!DeviceUtils.isMiuiLiteRom() && MiuiBlurUtils.isEnable() && MiuiBlurUtils.isEffectEnable(getContext())) {
            MiuiBlurUtils.setBackgroundBlur(mRootView, (int) ((getResources().getDisplayMetrics().density * 50.0f) + 0.5f));
            MiuiBlurUtils.setViewBlurMode(mRootView, 0);
            int[] logoColors = {
                getResources().getColor(R.color.app_about_logo_color1),
                getResources().getColor(R.color.app_about_logo_color2),
                getResources().getColor(R.color.app_about_logo_color3)
            };
            if (ViewUtils.isNightMode(getContext().getApplicationContext())) {
                mModeValue = 18;
            } else {
                mModeValue = 19;
            }
            enableTextBlur(mIconImageView, true, logoColors, new int[]{mModeValue, 100, 106});
            mIconImageView.setBackgroundResource(logoView);

            enableTextBlur(mTextIconImageView, true, logoColors, new int[]{mModeValue, 100, 106});
            mTextIconImageView.setBackgroundResource(textView);

            AndroidLog.d("VersionCard", "startLogoBlur: enabled");
        } else {
            mIconImageView.setBackgroundResource(logoLiteView);
            mTextIconImageView.setBackgroundResource(textViewLite);
        }
    }

    private void enableTextBlur(View view, boolean z, int[] iArr, int[] iArr2) {
        if (z) {
            MiuiBlurUtils.setViewBlurMode(view, 3);
            for (int i = 0; i < iArr.length; i++) {
                MiuiBlurUtils.addBackgroundBlenderColor(view, iArr[i], iArr2[i]);
            }
            return;
        }
        MiuiBlurUtils.setViewBlurMode(view, 0);
        MiuiBlurUtils.clearBackgroundBlendConfig(view);
    }

    public void setCardClickView(View view, View view2) {
        mActionBar = view2;
        mCardClickView = view;
        if (view != null) {
            view.setOnClickListener(this);
        }
        if (mNeedUpdate) {
            mUpdateText.setAccessibilityTraversalBefore(R.id.version_card_click_view);
            if (view2 != null) {
                view2.setAccessibilityTraversalBefore(R.id.update_hint_text);
            }
            if (mCardClickView != null) {
                mCardClickView.setContentDescription(mVersionName + " , " + getContext().getString(R.string.app_version_update));
            }
        }
    }

    public void stopLogoAnimation() {
        if (mAnimatorSet != null) {
            mAnimatorSet.end();
        }
    }

    public void setScrollValue(int value) {
        mScrollValue = value;
    }

    public void setAnimation(int i, View view, View view2) {
        mAboutAnimationController.startAnimation(i, mIconView, mUpdateText, mVersionLayout, view, view2);
    }
}
