package com.mcxiaochen.hyperdusk.about.widget;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.utils.AboutPhoneUtils;

import fan.os.SystemProperties;

public class DeviceInfoCard extends FrameLayout {

    private TextView mDeviceNameTitle;
    private TextView mDeviceInfoDeviceTitle, mDeviceInfoDeviceSummary;
    private TextView mDeviceInfoAndroidTitle, mDeviceInfoAndroidSummary;
    private TextView mDeviceInfoOSTitle, mDeviceInfoOSSummary;

    public DeviceInfoCard(@NonNull Context context) {
        this(context, null);
    }

    public DeviceInfoCard(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        initView();
    }

    private void initView() {
        LayoutInflater.from(getContext()).inflate(R.layout.app_device_info_item2, this, true);
        mDeviceNameTitle = findViewById(R.id.device_name);
        mDeviceInfoDeviceTitle = findViewById(R.id.device_info_device_title);
        mDeviceInfoDeviceSummary = findViewById(R.id.device_info_device_summary);
        mDeviceInfoAndroidTitle = findViewById(R.id.device_info_android_title);
        mDeviceInfoAndroidSummary = findViewById(R.id.device_info_android_summary);
        mDeviceInfoOSTitle = findViewById(R.id.device_info_os_title);
        mDeviceInfoOSSummary = findViewById(R.id.device_info_os_summary);

        refreshDeviceInfo();
    }

    public void refreshDeviceInfo() {
        String deviceName = "";
        try {
            deviceName = Settings.Global.getString(getContext().getContentResolver(), "device_name");
        } catch (Throwable ignored) {
        }
        if (TextUtils.isEmpty(deviceName)) {
            deviceName = SystemProperties.get("persist.sys.device_name", "");
        }
        String marketName = SystemProperties.get("ro.product.marketname", "");
        if (TextUtils.isEmpty(marketName)) {
            marketName = Build.MODEL;
        }
        if (TextUtils.isEmpty(deviceName)) {
            deviceName = marketName;
        }

        String androidVersion = SystemProperties.get("ro.build.version.release", "");
        if (TextUtils.isEmpty(androidVersion)) {
            androidVersion = Build.VERSION.RELEASE;
        }

        String osVersion = AboutPhoneUtils.addVersionSuffix(getContext());
        if (TextUtils.isEmpty(osVersion)) {
            osVersion = SystemProperties.get("ro.mi.os.version.incremental", "");
        }
        if (TextUtils.isEmpty(osVersion)) {
            osVersion = !TextUtils.isEmpty(Build.DISPLAY) ? Build.DISPLAY : androidVersion;
        }

        mDeviceNameTitle.setText(deviceName);
        mDeviceInfoDeviceTitle.setText(marketName);
        mDeviceInfoDeviceSummary.setText(com.mcxiaochen.hyperdusk.core.R.string.about_device_info_device);
        mDeviceInfoAndroidTitle.setText(androidVersion);
        mDeviceInfoAndroidSummary.setText(com.mcxiaochen.hyperdusk.core.R.string.about_device_info_android);
        mDeviceInfoOSTitle.setText(osVersion);
        mDeviceInfoOSSummary.setText(com.mcxiaochen.hyperdusk.core.R.string.about_device_info_os);
    }
}
