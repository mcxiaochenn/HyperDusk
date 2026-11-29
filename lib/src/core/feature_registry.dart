import 'package:flutter/material.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';

/// RemotePreferences 子功能开关 key（与原生侧 `HyperDuskKeys` 保持一致）。
abstract final class FeatureKeys {
  static const String backTapTorch = 'feature.back_tap_torch.enabled';
  static const String volumeUpDoubleClick =
      'feature.volume_up_double_click.enabled';
}

/// All-in-One 模块的一级功能大类标识。
enum BoxCategoryId {
  systemFramework,
  securityCore,
  systemUi,
  settingsApp,
  moreModules,
}

/// 规划中的分类功能预览条目（用于尚未集成具体 Hook 的预留菜单）。
class PlannedFeatureSpec {
  const PlannedFeatureSpec({required this.title, required this.summary});

  final String title;
  final String summary;
}

/// 一级系统分类菜单定义。
class BoxCategorySpec {
  const BoxCategorySpec({
    required this.id,
    required this.title,
    required this.summary,
    required this.description,
    required this.iconName,
    required this.fallbackIcon,
    required this.scopePackages,
    this.plannedFeatures = const <PlannedFeatureSpec>[],
    this.isPlannedOnly = false,
  });

  final BoxCategoryId id;
  final String title;
  final String summary;
  final String description;
  final String iconName;
  final IconData fallbackIcon;
  final List<String> scopePackages;
  final List<PlannedFeatureSpec> plannedFeatures;
  final bool isPlannedOnly;
}

/// 子功能详情页中展示的系统配置实时状态行。
class BoxFeatureSettingLine {
  const BoxFeatureSettingLine({required this.title, required this.valueOf});

  final String title;
  final String Function(ModuleState state) valueOf;
}

/// 独立子功能菜单定义。
class BoxFeatureSpec {
  const BoxFeatureSpec({
    required this.id,
    required this.preferenceKey,
    required this.primaryCategory,
    required this.categories,
    required this.groupTitle,
    required this.title,
    required this.summary,
    required this.description,
    required this.iconName,
    required this.fallbackIcon,
    required this.scopePackages,
    required this.settingsTarget,
    required this.settingsActionTitle,
    required this.settingsActionSummary,
    required this.settingLines,
    required this.runtimeHints,
    required this.summaryValueOf,
    required this.keywords,
    this.requiresScopeRestartForUi = false,
  });

  final String id;
  final String preferenceKey;
  final BoxCategoryId primaryCategory;
  final List<BoxCategoryId> categories;
  final String groupTitle;
  final String title;
  final String summary;
  final String description;
  final String iconName;
  final IconData fallbackIcon;
  final List<String> scopePackages;
  final String settingsTarget;
  final String settingsActionTitle;
  final String settingsActionSummary;
  final List<BoxFeatureSettingLine> settingLines;
  final List<String> runtimeHints;
  final String Function(ModuleState state) summaryValueOf;
  final List<String> keywords;
  final bool requiresScopeRestartForUi;
}

/// 搜索匹配结果。
class FeatureSearchResult {
  const FeatureSearchResult({required this.categories, required this.features});

  final List<BoxCategorySpec> categories;
  final List<BoxFeatureSpec> features;

  bool get isEmpty => categories.isEmpty && features.isEmpty;
}

/// All-in-One 声明式菜单与功能注册表。
///
/// 首页大类列表、分类二级菜单、子功能三级详情页以及全局搜索均基于本注册表驱动。
abstract final class FeatureRegistry {
  static const List<BoxCategorySpec> categories = <BoxCategorySpec>[
    BoxCategorySpec(
      id: BoxCategoryId.systemFramework,
      title: '系统框架',
      summary: '核心服务、按键手势执行与底层增强',
      description: '作用于 system_server，负责硬件按键拦截、手势事件分发与系统底层策略增强。',
      iconName: 'layers',
      fallbackIcon: Icons.memory_rounded,
      scopePackages: <String>['system'],
      plannedFeatures: <PlannedFeatureSpec>[
        PlannedFeatureSpec(
          title: '窗口与动画增强',
          summary: '预留分类 · 后续版本将接入小窗、动画速率与系统限制解除',
        ),
        PlannedFeatureSpec(
          title: '应用安装与包管理',
          summary: '预留分类 · 后续版本将接入核心校验与安装流程增强',
        ),
      ],
    ),
    BoxCategorySpec(
      id: BoxCategoryId.securityCore,
      title: '安全核心与快捷手势',
      summary: '快捷手势、背部轻敲与系统增强入口',
      description: '作用于 com.miui.securitycore，负责在系统快捷手势与背部轻敲设置页中扩展增强选项。',
      iconName: 'tune',
      fallbackIcon: Icons.touch_app_rounded,
      scopePackages: <String>['com.miui.securitycore', 'system'],
    ),
    BoxCategorySpec(
      id: BoxCategoryId.systemUi,
      title: '系统界面',
      summary: '状态栏、控制中心、锁屏与手电筒接收',
      description:
          '作用于 com.android.systemui，当前负责接收手电筒翻转广播，并为后续状态栏与控制中心增强预留菜单结构。',
      iconName: 'theme',
      fallbackIcon: Icons.dashboard_customize_rounded,
      scopePackages: <String>['com.android.systemui'],
      plannedFeatures: <PlannedFeatureSpec>[
        PlannedFeatureSpec(
          title: '状态栏与网速图标',
          summary: '预留分类 · 后续版本将提供时间格式、状态图标精简与布局自定义',
        ),
        PlannedFeatureSpec(
          title: '控制中心与锁屏',
          summary: '预留分类 · 后续版本将提供磁贴列数、背景模糊与锁屏快捷入口增强',
        ),
      ],
    ),
    BoxCategorySpec(
      id: BoxCategoryId.settingsApp,
      title: '系统设置',
      summary: '系统设置集成与注入探针',
      description: '作用于 com.android.settings，当前运行注入状态探针，用于验证设置进程环境并为后续设置项定制留位。',
      iconName: 'settings',
      fallbackIcon: Icons.settings_applications_rounded,
      scopePackages: <String>['com.android.settings'],
      plannedFeatures: <PlannedFeatureSpec>[
        PlannedFeatureSpec(
          title: '系统设置菜单定制',
          summary: '预留分类 · 后续版本将支持隐藏冗余入口与快捷跳转增强',
        ),
      ],
    ),
    BoxCategorySpec(
      id: BoxCategoryId.moreModules,
      title: '系统桌面与更多应用',
      summary: '桌面布局、电池与性能等规划中模块',
      description: '为后续接入 com.miui.home、安全中心及系统应用预留的分类容器；当前版本尚未向作用域添加这些包名。',
      iconName: 'gridView',
      fallbackIcon: Icons.widgets_rounded,
      scopePackages: <String>[],
      isPlannedOnly: true,
      plannedFeatures: <PlannedFeatureSpec>[
        PlannedFeatureSpec(
          title: '系统桌面（Launcher）',
          summary: '规划中 · 桌面网格、文件夹模糊、隐藏图标名称与近期任务布局',
        ),
        PlannedFeatureSpec(title: '电量与性能调度', summary: '规划中 · 刷新率锁定、温控与后台策略增强'),
      ],
    ),
  ];

  static final List<BoxFeatureSpec> features = <BoxFeatureSpec>[
    BoxFeatureSpec(
      id: 'volume_up_double_click',
      preferenceKey: FeatureKeys.volumeUpDoubleClick,
      primaryCategory: BoxCategoryId.securityCore,
      categories: const <BoxCategoryId>[
        BoxCategoryId.securityCore,
        BoxCategoryId.systemFramework,
      ],
      groupTitle: '快捷手势',
      title: '双击音量上键',
      summary: '灭屏时双击音量上键，执行与「双击电源键」相同的动作',
      description: '在系统「快捷手势」页面注入「双击音量上键」配置入口，并在 system_server 侧旁路监听按键；仅在灭屏（含 AOD）且非通话/媒体播放状态触发。',
      iconName: 'volumeUp',
      fallbackIcon: Icons.volume_up_rounded,
      scopePackages: const <String>['system', 'com.miui.securitycore'],
      settingsTarget: 'shortcut',
      settingsActionTitle: '配置双击音量上键动作',
      settingsActionSummary: '跳转系统「快捷手势」设置页选择触发动作',
      settingLines: <BoxFeatureSettingLine>[
        BoxFeatureSettingLine(
          title: '当前绑定动作',
          valueOf: (state) => state.doubleClickVolumeUpLabel,
        ),
      ],
      runtimeHints: const <String>[
        '按键执行侧开关实时生效，关闭后立即停止触发，无需重启手机。',
        '设置页入口注入依赖安全核心进程；关闭子开关后需重开快捷手势页面才会隐藏该行。',
        '触发前会自动唤醒屏幕，并保留两次正常音量调节步进。',
        '当前仅适配国内版 HyperOS（国际版双击电源键页面会自动关闭）。',
      ],
      summaryValueOf: (state) => state.doubleClickVolumeUpLabel,
      keywords: const <String>[
        '音量',
        '双击',
        '快捷手势',
        '电源键',
        '相机',
        '手电筒',
        'volume',
      ],
      requiresScopeRestartForUi: true,
    ),
    BoxFeatureSpec(
      id: 'back_tap_torch',
      preferenceKey: FeatureKeys.backTapTorch,
      primaryCategory: BoxCategoryId.securityCore,
      categories: const <BoxCategoryId>[
        BoxCategoryId.securityCore,
        BoxCategoryId.systemFramework,
        BoxCategoryId.systemUi,
      ],
      groupTitle: '背部轻敲',
      title: '背部轻敲 · 手电筒',
      summary: '补全「轻敲两下 / 三下 → 手电筒」选项并修复点亮逻辑',
      description:
          '向系统「背部轻敲」下拉列表补全缺失的「手电筒」选项，拦截重启/切用户时系统清除该配置的行为，并将触发广播修正为标准翻转模式。',
      iconName: 'screenCapture',
      fallbackIcon: Icons.flashlight_on_rounded,
      scopePackages: const <String>[
        'system',
        'com.miui.securitycore',
        'com.android.systemui',
      ],
      settingsTarget: 'backtap',
      settingsActionTitle: '配置背部轻敲动作',
      settingsActionSummary: '跳转系统「背部轻敲」设置页调整轻敲两下或三下',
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
        '手电筒触发修正开关实时生效；关闭后保留已有系统设置值，不会误清空你的配置。',
        '背部轻敲传感器受系统限制仅在亮屏状态下注册与响应。',
        'LED 控制仍交由 SystemUI 原生控制器执行，模块不直接操作硬件节点。',
      ],
      summaryValueOf: (state) => '双击 · ${state.backDoubleTapLabel}',
      keywords: const <String>['背部', '轻敲', '手电筒', '敲击', 'backtap', 'torch'],
      requiresScopeRestartForUi: true,
    ),
  ];

  static BoxCategorySpec categoryById(BoxCategoryId id) {
    return categories.firstWhere((item) => item.id == id);
  }

  /// 获取某分类下关联的子功能列表（主归属或跨进程协作关联均包含）。
  static List<BoxFeatureSpec> featuresForCategory(BoxCategoryId id) {
    return features
        .where((item) => item.categories.contains(id))
        .toList(growable: false);
  }

  /// 统计某分类下处于激活状态的子功能数量。
  static int activeCountForCategory(BoxCategoryId id, ModuleState state) {
    return featuresForCategory(id)
        .where((feature) => state.isFeatureActive(feature.preferenceKey))
        .length;
  }

  /// 搜索一级分类与子功能。
  static FeatureSearchResult search(String rawQuery) {
    final query = rawQuery.trim().toLowerCase();
    if (query.isEmpty) {
      return const FeatureSearchResult(
        categories: <BoxCategorySpec>[],
        features: <BoxFeatureSpec>[],
      );
    }

    final matchedCategories = categories
        .where(
          (cat) =>
              cat.title.toLowerCase().contains(query) ||
              cat.summary.toLowerCase().contains(query) ||
              cat.scopePackages.any((pkg) => pkg.toLowerCase().contains(query)),
        )
        .toList(growable: false);

    final matchedFeatures = features
        .where(
          (feat) =>
              feat.title.toLowerCase().contains(query) ||
              feat.summary.toLowerCase().contains(query) ||
              feat.groupTitle.toLowerCase().contains(query) ||
              feat.keywords.any((kw) => kw.toLowerCase().contains(query)),
        )
        .toList(growable: false);

    return FeatureSearchResult(
      categories: matchedCategories,
      features: matchedFeatures,
    );
  }

  static String scopeTitle(String scope) {
    return switch (scope) {
      'system' => '系统框架',
      'com.android.settings' => '系统设置',
      'com.android.systemui' => '系统界面',
      'com.miui.securitycore' => '安全核心',
      _ => scope,
    };
  }

  static String scopeSummary(String scope) {
    return switch (scope) {
      'system' => 'system_server · 按键监听与手势分发',
      'com.android.settings' => '系统设置 · 进程注入探针',
      'com.android.systemui' => '系统界面 · 手电筒广播接收',
      'com.miui.securitycore' => '安全核心 · 快捷手势页 UI 注入',
      _ => '已启用作用域',
    };
  }
}
