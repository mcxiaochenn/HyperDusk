/*
 * This file is part of HyperDusk.
 *
 * HyperDusk is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * Copyright (C) 2026 HyperDusk Contributors
 */
package com.mcxiaochen.hyperdusk.config;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 跨模块共享常量。
 *
 * 仅存放编译期常量与基础集合，避免在模块 App 进程与被注入进程之间引入类加载耦合。
 */
public final class HyperDuskKeys {

    public static final String TAG = "HyperDusk";
    public static final String MODULE_PACKAGE = "com.mcxiaochen.hyperdusk";
    public static final String CHANNEL_NAME = "com.mcxiaochen.hyperdusk/xposed";

    /** RemotePreferences 分组名，模块 App 写入端与被注入进程读取端必须一致。 */
    public static final String PREFS_GROUP = "hyperdusk";

    /** 模块全局总开关。 */
    public static final String PREF_MODULE_ENABLED = "module.enabled";

    /** 应用内更新配置（通道：stable/ci；渠道：cn/global）。 */
    public static final String PREF_UPDATE_CHANNEL = "update.channel";
    public static final String PREF_UPDATE_MIRROR = "update.mirror";

    /** 子功能独立开关 key（RemotePreferences）。 */
    public static final String FEATURE_BACK_TAP_TORCH = "feature.back_tap_torch.enabled";
    public static final String FEATURE_VOLUME_UP_DOUBLE_CLICK = "feature.volume_up_double_click.enabled";
    public static final String FEATURE_THEME_IMPORT = "feature.theme_import.enabled";

    /** 魔改向：OPPO（欢律系）耳机原生适配开关组（全部默认关闭）。 */
    public static final String FEATURE_OPPO_HEADSET = "feature.oppo_headset.enabled";
    public static final String FEATURE_OPPO_HEADSET_POPUP = "feature.oppo_headset.popup_enabled";
    public static final String FEATURE_OPPO_HEADSET_ISLAND = "feature.oppo_headset.island_enabled";
    public static final String FEATURE_OPPO_HEADSET_ARTWORK = "feature.oppo_headset.online_artwork_enabled";

    /** 默认关闭的子功能 key 集合。 */
    public static final Set<String> DEFAULT_OFF_FEATURE_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        FEATURE_OPPO_HEADSET,
        FEATURE_OPPO_HEADSET_POPUP,
        FEATURE_OPPO_HEADSET_ISLAND,
        FEATURE_OPPO_HEADSET_ARTWORK
    )));

    /** 允许读写的子功能开关白名单。 */
    public static final List<String> FEATURE_KEYS = Collections.unmodifiableList(Arrays.asList(
        FEATURE_BACK_TAP_TORCH,
        FEATURE_VOLUME_UP_DOUBLE_CLICK,
        FEATURE_THEME_IMPORT,
        FEATURE_OPPO_HEADSET,
        FEATURE_OPPO_HEADSET_POPUP,
        FEATURE_OPPO_HEADSET_ISLAND,
        FEATURE_OPPO_HEADSET_ARTWORK
    ));

    /** 系统 Settings.System 配置项 key。 */
    public static final String SETTING_VOLUME_UP_DOUBLE_CLICK = "hyperdusk_double_click_volume_up";
    public static final String SETTING_BACK_DOUBLE_TAP = "back_double_tap";
    public static final String SETTING_BACK_TRIPLE_TAP = "back_triple_tap";

    /** 小米蓝牙耳机数据与资源 ContentProvider 常量（用于跨进程状态快照与高清贴图分发）。 */
    public static final String XIAOMI_HEADSET_DATA_AUTHORITY = "com.android.bluetooth.ble.app.headsetdata.provider";
    public static final String XIAOMI_HEADSET_RES_AUTHORITY = "com.android.bluetooth.ble.app.headset.provider";
    public static final String METHOD_HYPERDUSK_DUMP_SESSION = "hyperdusk_dump_session";
    public static final String OPPO_VIRTUAL_DEVICE_ID_PREFIX = "9900";

    /** 固定作用域包名（与 META-INF/xposed/scope.list 保持一致）。 */
    public static final String PKG_SYSTEM = "system";
    public static final String PKG_SETTINGS = "com.android.settings";
    public static final String PKG_SYSTEMUI = "com.android.systemui";
    public static final String PKG_SECURITYCORE = "com.miui.securitycore";
    public static final String PKG_THEMEMANAGER = "com.android.thememanager";
    public static final String PKG_XIAOMI_BLUETOOTH = "com.xiaomi.bluetooth";
    public static final String PKG_MILINK_SERVICE = "com.milink.service";
    public static final String PKG_HEYTAP_HEADSET = "com.heytap.headset";
    public static final String PROCESS_SYSTEM_SERVER = "system_server";

    public static final List<String> MODULE_SCOPES = Collections.unmodifiableList(Arrays.asList(
        PKG_SYSTEM,
        PKG_SETTINGS,
        PKG_SYSTEMUI,
        PKG_SECURITYCORE,
        PKG_THEMEMANAGER,
        PKG_XIAOMI_BLUETOOTH,
        PKG_MILINK_SERVICE
    ));

    private HyperDuskKeys() {
    }
}
