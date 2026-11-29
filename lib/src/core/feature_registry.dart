import 'package:flutter/material.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';

/// RemotePreferences 子功能开关 key（与原生侧 `HyperDuskKeys` 保持一致）。
abstract final class FeatureKeys {
  static const String backTapTorch = 'feature.back_tap_torch.enabled';
  static const String volumeUpDoubleClick =
      'feature.volume_up_double_click.enabled';
}

/// 一级系统界面分类（按用户可感知的手机界面划分）。
class AppMenuCategory {
  const AppMenuCategory({
    required this.id,
    required this.title,
    required this.summary,
    required this.iconName,
    required this.fallbackIcon,
    required this.sections,
    required this.affectedScopes,
  });

  final String id;
  final String title;
  final String summary;
  final String iconName;
  final IconData fallbackIcon;
  final List<AppMenuSection> sections;
  final List<String> affectedScopes;

  List<BoxFeatureSpec> get allFeatures =>
      sections.expand((section) => section.features).toList(growable: false);
}

/// 二级系统设置分组/子菜单。
class AppMenuSection {
  const AppMenuSection({
    required this.id,
    required this.title,
    required this.summary,
    required this.iconName,
    required this.fallbackIcon,
    required this.features,
    required this.affectedScopes,
  });

  final String id;
  final String title;
  final String summary;
  final String iconName;
  final IconData fallbackIcon;
  final List<BoxFeatureSpec> features;
  final List<String> affectedScopes;
}

/// 子功能详情页中展示的系统配置实时状态行。
class BoxFeatureSettingLine {
  const BoxFeatureSettingLine({required this.title, required this.valueOf});

  final String title;
  final String Function(ModuleState state) valueOf;
}

/// 独立子功能菜单定义（每个子功能仅归属唯一路径，不跨菜单重复出现）。
class BoxFeatureSpec {
  const BoxFeatureSpec({
    required this.id,
    required this.preferenceKey,
    required this.categoryTitle,
    required this.sectionTitle,
    required this.title,
    required this.summary,
    required this.description,
    required this.iconName,
    required this.fallbackIcon,
    required this.affectedScopes,
    required this.settingsTarget,
    required this.settingsActionTitle,
    required this.settingsActionSummary,
    required this.settingLines,
    required this.runtimeHints,
    required this.summaryValueOf,
    required this.keywords,
  });

  final String id;
  final String preferenceKey;
  final String categoryTitle;
  final String sectionTitle;
  final String title;
  final String summary;
  final String description;
  final String iconName;
  final IconData fallbackIcon;

  /// 开关变更后需要重启以刷新设置界面的作用域列表。
  final List<String> affectedScopes;

  final String settingsTarget;
  final String settingsActionTitle;
  final String settingsActionSummary;
  final List<BoxFeatureSettingLine> settingLines;
  final List<String> runtimeHints;
  final String Function(ModuleState state) summaryValueOf;
  final List<String> keywords;
}

/// 全局搜索匹配结果。
class FeatureSearchResult {
  const FeatureSearchResult({required this.sections, required this.features});

  final List<AppMenuSection> sections;
  final List<BoxFeatureSpec> features;

  bool get isEmpty => sections.isEmpty && features.isEmpty;
}

/// 声明式菜单与功能注册表。
///
/// 按用户可感知的系统界面路径组织：`系统设置 → 快捷手势 → 子功能`，
/// 同一个功能仅在对应界面菜单出现一次。
abstract final class FeatureRegistry {
  static final BoxFeatureSpec volumeUpDoubleClickFeature = BoxFeatureSpec(
    id: 'volume_up_double_click',
    preferenceKey: FeatureKeys.volumeUpDoubleClick,
    categoryTitle: '系统设置',
    sectionTitle: '快捷手势',
    title: '双击音量上键',
    summary: '在「快捷手势」内显示入口，并在灭屏时双击音量上键触发所选动作',
    description: '控制是否在系统设置「快捷手势」页面显示「双击音量上键」入口，以及灭屏双击音量上键的触发能力。',
    iconName: 'volumeUp',
    fallbackIcon: Icons.volume_up_rounded,
    affectedScopes: const <String>['com.miui.securitycore'],
    settingsTarget: 'shortcut',
    settingsActionTitle: '配置双击音量上键动作',
    settingsActionSummary: '跳转系统「快捷手势」页面选择绑定动作',
    settingLines: <BoxFeatureSettingLine>[
      BoxFeatureSettingLine(
        title: '当前绑定动作',
        valueOf: (state) => state.doubleClickVolumeUpLabel,
      ),
    ],
    runtimeHints: const <String>[
      '开启或关闭开关后，在右上角重启设置相关作用域即可同步系统设置内入口的显示与隐藏（无需重启手机）。',
      '系统框架触发端随开关实时生效：关闭后按键响应立即停用。',
      '仅在灭屏（含 AOD）且非通话或媒体播放时触发，保留正常音量步进。',
    ],
    summaryValueOf: (state) => state.doubleClickVolumeUpLabel,
    keywords: const <String>['音量', '双击', '快捷手势', '电源键', '相机', '手电筒'],
  );

  static final BoxFeatureSpec backTapTorchFeature = BoxFeatureSpec(
    id: 'back_tap_torch',
    preferenceKey: FeatureKeys.backTapTorch,
    categoryTitle: '系统设置',
    sectionTitle: '快捷手势',
    title: '背部轻敲 · 手电筒',
    summary: '在「背部轻敲」选项中补全「手电筒」，并启用敲击开关灯能力',
    description: '控制是否在系统设置「背部轻敲」下拉列表中显示「手电筒」选项，以及轻敲背部两下/三下开关手电筒的能力。',
    iconName: 'screenCapture',
    fallbackIcon: Icons.flashlight_on_rounded,
    affectedScopes: const <String>['com.miui.securitycore'],
    settingsTarget: 'backtap',
    settingsActionTitle: '配置背部轻敲动作',
    settingsActionSummary: '跳转系统「背部轻敲」页面调整轻敲两下或三下',
    settingLines: <BoxFeatureSettingLine>[
      BoxFeatureSettingLine(
        title: '轻敲两下',
        valueOf: (state) => state.backDoubleTapLabel,
      ),
      BoxFeatureSettingLine(
        title: '轻敲三下',
        valueOf: (state) => state.backTripleTapLabel,
      ),
    ],
    runtimeHints: const <String>[
      '开启或关闭开关后，在右上角重启设置相关作用域即可刷新下拉列表选项（无需重启手机）。',
      '关闭开关后手电筒触发立即停用，同时保留你原有的系统设置值。',
      '背部轻敲传感器受系统限制仅在亮屏状态响应。',
    ],
    summaryValueOf: (state) => '双击 · ${state.backDoubleTapLabel}',
    keywords: const <String>['背部', '轻敲', '手电筒', '敲击'],
  );

  static final AppMenuSection gestureShortcutSection = AppMenuSection(
    id: 'gesture_shortcut',
    title: '快捷手势',
    summary: '双击音量上键、背部轻敲手电筒增强',
    iconName: 'tune',
    fallbackIcon: Icons.touch_app_rounded,
    features: <BoxFeatureSpec>[volumeUpDoubleClickFeature, backTapTorchFeature],
    affectedScopes: const <String>[
      'com.miui.securitycore',
      'com.android.settings',
    ],
  );

  static final List<AppMenuCategory> categories = <AppMenuCategory>[
    AppMenuCategory(
      id: 'system_settings',
      title: '系统设置',
      summary: '快捷手势与按键交互增强',
      iconName: 'settings',
      fallbackIcon: Icons.settings_rounded,
      sections: <AppMenuSection>[gestureShortcutSection],
      affectedScopes: const <String>[
        'com.miui.securitycore',
        'com.android.settings',
      ],
    ),
  ];

  static final List<BoxFeatureSpec> allFeatures = categories
      .expand((c) => c.allFeatures)
      .toList(growable: false);

  /// 首页 / 设置页右上角可执行热重启的作用域列表。
  static const List<String> restartableAppScopes = <String>[
    'com.miui.securitycore',
    'com.android.settings',
    'com.android.systemui',
    'system',
  ];

  static int activeFeatureCount(
    List<BoxFeatureSpec> features,
    ModuleState state,
  ) {
    return features
        .where((feature) => state.isFeatureActive(feature.preferenceKey))
        .length;
  }

  static FeatureSearchResult search(String rawQuery) {
    final query = rawQuery.trim().toLowerCase();
    if (query.isEmpty) {
      return const FeatureSearchResult(
        sections: <AppMenuSection>[],
        features: <BoxFeatureSpec>[],
      );
    }

    final matchedSections = categories
        .expand((cat) => cat.sections)
        .where(
          (sec) =>
              sec.title.toLowerCase().contains(query) ||
              sec.summary.toLowerCase().contains(query),
        )
        .toList(growable: false);

    final matchedFeatures = allFeatures
        .where(
          (feat) =>
              feat.title.toLowerCase().contains(query) ||
              feat.summary.toLowerCase().contains(query) ||
              feat.sectionTitle.toLowerCase().contains(query) ||
              feat.keywords.any((kw) => kw.toLowerCase().contains(query)),
        )
        .toList(growable: false);

    return FeatureSearchResult(
      sections: matchedSections,
      features: matchedFeatures,
    );
  }

  static String scopeTitle(String scope) {
    return switch (scope) {
      'system' => '系统框架（软重启）',
      'com.android.settings' => '系统设置',
      'com.android.systemui' => '系统界面',
      'com.miui.securitycore' => '安全核心（快捷手势宿主）',
      _ => scope,
    };
  }

  static String scopeSummary(String scope) {
    return switch (scope) {
      'system' => 'system_server · 常驻手势执行与策略（改开关无需重启手机）',
      'com.android.settings' => '系统设置 · 设置页面与注入探针',
      'com.android.systemui' => '系统界面 · 手电筒控制接收',
      'com.miui.securitycore' => '安全核心 · 承载系统「快捷手势」与「背部轻敲」页面',
      _ => '已启用作用域',
    };
  }
}
