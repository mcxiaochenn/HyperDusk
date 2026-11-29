package com.mcxiaochen.hyperdusk.config

/**
 * 跨模块共享常量定义。
 *
 * 仅存放编译期常量与基础集合，避免在模块 App 进程与被注入进程之间引入类加载耦合。
 */
internal object HyperDuskKeys {
    const val TAG = "HyperDusk"
    const val CHANNEL_NAME = "com.mcxiaochen.hyperdusk/xposed"

    /** RemotePreferences 分组名，模块 App 写入端与被注入进程读取端必须一致。 */
    const val PREFS_GROUP = "hyperdusk"

    /** 模块全局总开关。 */
    const val PREF_MODULE_ENABLED = "module.enabled"

    /** 子功能独立开关 key（RemotePreferences）。 */
    const val FEATURE_BACK_TAP_TORCH = "feature.back_tap_torch.enabled"
    const val FEATURE_VOLUME_UP_DOUBLE_CLICK = "feature.volume_up_double_click.enabled"
    const val FEATURE_THEME_IMPORT = "feature.theme_import.enabled"

    /** 允许通过 MethodChannel 读写的子功能开关白名单。 */
    val FEATURE_KEYS = listOf(
        FEATURE_BACK_TAP_TORCH,
        FEATURE_VOLUME_UP_DOUBLE_CLICK,
        FEATURE_THEME_IMPORT,
    )

    /** 系统 Settings.System 配置项 key。 */
    const val SETTING_VOLUME_UP_DOUBLE_CLICK = "hyperdusk_double_click_volume_up"
    const val SETTING_BACK_DOUBLE_TAP = "back_double_tap"
    const val SETTING_BACK_TRIPLE_TAP = "back_triple_tap"

    /** 固定作用域包名（与 META-INF/xposed/scope.list 保持一致）。 */
    const val PKG_SYSTEM = "system"
    const val PKG_SETTINGS = "com.android.settings"
    const val PKG_SYSTEMUI = "com.android.systemui"
    const val PKG_SECURITYCORE = "com.miui.securitycore"
    const val PKG_THEMEMANAGER = "com.android.thememanager"
    const val PROCESS_SYSTEM_SERVER = "system_server"

    val MODULE_SCOPES = listOf(
        PKG_SYSTEM,
        PKG_SETTINGS,
        PKG_SYSTEMUI,
        PKG_SECURITYCORE,
        PKG_THEMEMANAGER,
    )
}
