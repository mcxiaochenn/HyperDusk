import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hyperdusk/src/app.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/app_meta.dart';
import 'package:hyperdusk/src/core/core_gateway.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/format/action_label.dart';
import 'package:hyperdusk/src/ui/pages/about_page.dart';
import 'package:hyperdusk/src/ui/pages/category_page.dart';
import 'package:hyperdusk/src/ui/pages/feature_detail_page.dart';
import 'package:hyperdusk/src/ui/pages/module_settings_page.dart';
import 'package:hyperdusk/src/ui/pages/scope_page.dart';
import 'package:hyperdusk/src/ui/widgets/restart_scope_action.dart';

void main() {
  testWidgets('首页展示三标签底栏、状态横幅与系统设置入口且无规划占位', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    expect(find.text('模块已激活'), findsOneWidget);
    expect(find.text('LSPosed 2.2.1 · API 102'), findsOneWidget);
    expect(find.text('系统设置'), findsOneWidget);
    expect(find.text('主题商店'), findsOneWidget);
    expect(find.text('主页'), findsOneWidget);
    expect(find.text('设置'), findsOneWidget);
    expect(find.text('关于'), findsOneWidget);

    // 确认已彻底去除规划中提示
    expect(find.textContaining('规划中'), findsNothing);
    expect(find.textContaining('即将支持'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('按用户界面路径导航：系统设置 → 快捷手势 → 背部轻敲详情页并切换开关', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.text('系统设置'));
    await tester.pumpAndSettle();
    expect(find.byType(CategoryPage), findsOneWidget);
    expect(find.text('快捷手势'), findsOneWidget);

    await tester.tap(find.text('快捷手势'));
    await tester.pumpAndSettle();
    expect(find.byType(SectionPage), findsOneWidget);
    expect(find.text('双击音量上键'), findsOneWidget);
    expect(find.text('背部轻敲 · 手电筒'), findsOneWidget);

    await tester.tap(find.text('背部轻敲 · 手电筒'));
    await tester.pumpAndSettle();
    expect(find.byType(FeatureDetailPage), findsOneWidget);
    expect(find.text('轻敲两下'), findsOneWidget);
    expect(find.text('相机'), findsOneWidget);
    expect(find.text('轻敲三下'), findsOneWidget);
    expect(find.text('截屏'), findsOneWidget);

    final switchPref = tester.widget<MiuixSwitchPreference>(
      find.byType(MiuixSwitchPreference),
    );
    expect(switchPref.enabled, isTrue);
    expect(switchPref.value, isTrue);

    await tester.tap(find.byType(MiuixSwitchPreference));
    await tester.pumpAndSettle();
    expect(gateway.lastFeatureKey, FeatureKeys.backTapTorch);
    expect(gateway.lastFeatureValue, isFalse);
    expect(tester.takeException(), isNull);
  });

  testWidgets('单作用域详情页点击右上角重启按钮弹出确定/取消框', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.text('系统设置'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('快捷手势'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('双击音量上键'));
    await tester.pumpAndSettle();

    final restartBtn = find.descendant(
      of: find.byType(FeatureDetailPage),
      matching: find.byType(RestartScopeButton),
    );
    await tester.tap(restartBtn);
    await tester.pumpAndSettle();

    expect(find.text('重启作用域'), findsOneWidget);
    expect(find.textContaining('com.miui.securitycore'), findsWidgets);
    await tester.tap(find.text('确定'));
    await tester.pumpAndSettle();

    expect(gateway.lastRestartScopes, <String>['com.miui.securitycore']);
    expect(tester.takeException(), isNull);
  });

  testWidgets('多作用域页面点击右上角重启按钮弹出复选框列表', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.byType(RestartScopeButton).first);
    await tester.pumpAndSettle();

    expect(find.text('选择要重启的作用域'), findsOneWidget);
    expect(find.byType(MiuixCheckboxPreference), findsNWidgets(5));

    // 默认勾选前 4 个应用作用域（system 默认不勾选），取消其中一个后再确定
    await tester.tap(find.text('com.android.systemui'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确定 (3)'));
    await tester.pumpAndSettle();

    expect(gateway.lastRestartScopes, <String>[
      'com.miui.securitycore',
      'com.android.settings',
      'com.android.thememanager',
    ]);
    expect(tester.takeException(), isNull);
  });

  testWidgets('按用户界面路径导航：主题商店 → 本地主题 → 允许用户导入自己的主题并跳转', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.text('主题商店'));
    await tester.pumpAndSettle();
    expect(find.byType(CategoryPage), findsOneWidget);
    expect(find.text('本地主题'), findsOneWidget);

    await tester.tap(find.text('本地主题'));
    await tester.pumpAndSettle();
    expect(find.byType(SectionPage), findsOneWidget);
    expect(find.text('允许用户导入自己的主题'), findsOneWidget);

    await tester.tap(find.text('允许用户导入自己的主题'));
    await tester.pumpAndSettle();
    expect(find.byType(FeatureDetailPage), findsOneWidget);
    expect(find.text('仅限本地 SD 卡导入 (.mtz)'), findsOneWidget);

    await tester.tap(find.text('打开主题商店'));
    await tester.pumpAndSettle();
    expect(gateway.lastOpenedSettings, 'thememanager');

    await tester.tap(find.byType(MiuixSwitchPreference));
    await tester.pumpAndSettle();
    expect(gateway.lastFeatureKey, FeatureKeys.themeImport);
    expect(gateway.lastFeatureValue, isFalse);
    expect(tester.takeException(), isNull);
  });

  testWidgets('首页搜索可直达双击音量上键并跳转系统设置', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.byType(TextField));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), '音量');
    await tester.pumpAndSettle();

    await tester.tap(find.text('双击音量上键').first);
    await tester.pumpAndSettle();

    expect(find.byType(FeatureDetailPage), findsOneWidget);
    await tester.tap(find.text('配置双击音量上键动作'));
    await tester.pumpAndSettle();
    expect(gateway.lastOpenedSettings, 'shortcut');
    expect(tester.takeException(), isNull);
  });

  testWidgets('设置 Tab 支持切换悬浮底栏与查看作用域，关于 Tab 展示 HyperCeiler 鸣谢', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.text('设置'));
    await tester.pumpAndSettle();
    expect(find.byType(ModuleSettingsPage), findsOneWidget);
    expect(find.text('悬浮底部导航栏'), findsOneWidget);

    await tester.tap(find.text('悬浮底部导航栏'));
    await tester.pumpAndSettle();
    expect(find.byType(MiuixFloatingNavigationBar), findsOneWidget);

    final navRect = tester.getRect(find.byType(MiuixFloatingNavigationBar));
    final screenWidth =
        tester.view.physicalSize.width / tester.view.devicePixelRatio;
    final screenHeight =
        tester.view.physicalSize.height / tester.view.devicePixelRatio;
    expect(navRect.height, lessThan(140));
    expect(navRect.bottom, closeTo(screenHeight, 1.0));
    expect(navRect.top, greaterThan(screenHeight / 2));
    expect(navRect.center.dx, closeTo(screenWidth / 2, 1.0));

    await tester.tap(find.byType(MiuixFloatingNavigationBarItem).at(2));
    await tester.pumpAndSettle();
    expect(find.byType(AboutPage), findsOneWidget);
    expect(find.text('HyperCeiler'), findsOneWidget);

    await tester.tap(find.text('HyperCeiler'));
    await tester.pumpAndSettle();
    expect(gateway.lastOpenedUrl, kHyperCeilerUrl);

    final aboutScrollable = find.descendant(
      of: find.byType(AboutPage),
      matching: find.byType(Scrollable),
    );
    await tester.scrollUntilVisible(
      find.text('查看开源许可'),
      200,
      scrollable: aboutScrollable,
    );
    expect(find.text('查看开源许可'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('框架未连接时禁用开关但保留系统设置值，Rust 失败时展示重试并可跳转', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _unavailableStatus,
      module: _unavailableModule,
    );
    await _pumpHome(tester, core: const _FailingCoreGateway(), xposed: gateway);

    expect(find.text('Rust 核心初始化失败'), findsOneWidget);
    expect(find.text('重试'), findsOneWidget);

    await tester.tap(find.text('系统设置'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('快捷手势'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('双击音量上键'));
    await tester.pumpAndSettle();

    expect(find.text('相机'), findsOneWidget);
    final detailSwitch = tester.widget<MiuixSwitchPreference>(
      find.byType(MiuixSwitchPreference),
    );
    expect(detailSwitch.enabled, isFalse);

    await tester.tap(find.bySemanticsLabel('返回').first);
    await tester.pumpAndSettle();
    await tester.tap(find.bySemanticsLabel('返回').first);
    await tester.pumpAndSettle();
    await tester.tap(find.bySemanticsLabel('返回').first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('设置'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('作用域与运行状态'));
    await tester.pumpAndSettle();
    expect(find.byType(ScopePage), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  group('动作名映射与模型解析', () {
    test('已知 function 值映射为中文名', () {
      expect(actionLabel('turn_on_torch'), '手电筒');
      expect(actionLabel('launch_camera'), '相机');
      expect(actionLabel('launch_smarthome'), '小米一指连');
      expect(actionLabel('mi_pay'), '公交·Mi Pay·门卡');
      expect(actionLabel('screen_shot'), '截屏');
    });

    test('none / null / 空串统一显示未设置', () {
      expect(actionLabel(null), '未设置');
      expect(actionLabel('none'), '未设置');
      expect(actionLabel('   '), '未设置');
    });

    test('ModuleState 与 RestartScopesResult 解析正确', () {
      final state = ModuleState.fromMap(<String, Object?>{
        'available': true,
        'enabled': true,
        'features': <String, Object?>{
          FeatureKeys.backTapTorch: false,
          FeatureKeys.volumeUpDoubleClick: true,
        },
      });
      expect(state.isFeatureActive(FeatureKeys.backTapTorch), isFalse);
      expect(state.isFeatureActive(FeatureKeys.volumeUpDoubleClick), isTrue);

      final restart = RestartScopesResult.fromMap(<String, Object?>{
        'ok': false,
        'noRoot': true,
        'succeeded': <Object?>[],
        'failed': <Object?>['com.miui.securitycore'],
        'message': '无 Root 权限',
      });
      expect(restart.ok, isFalse);
      expect(restart.noRoot, isTrue);
      expect(restart.failed, <String>['com.miui.securitycore']);
    });

    test('FeatureRegistry.search 仅返回用户界面菜单中的真实项', () {
      final byBackTap = FeatureRegistry.search('背部轻敲');
      expect(byBackTap.features.length, 1);
      expect(byBackTap.features.first.id, 'back_tap_torch');

      final byTorch = FeatureRegistry.search('手电筒');
      expect(byTorch.features.any((f) => f.id == 'back_tap_torch'), isTrue);
    });
  });
}

Future<void> _pumpHome(
  WidgetTester tester, {
  required CoreGateway core,
  required XposedGateway xposed,
}) async {
  tester.view.physicalSize = const Size(800, 2200);
  tester.view.devicePixelRatio = 2.0;
  addTearDown(tester.view.reset);

  await tester.pumpWidget(
    HyperDuskApp(
      controller: AppController(coreGateway: core, xposedGateway: xposed),
    ),
  );
  await tester.pumpAndSettle();
}

const _connectedStatus = XposedStatus(
  connected: true,
  message: '框架服务已连接。',
  frameworkName: 'LSPosed',
  frameworkVersion: '2.2.1',
  apiVersion: 102,
);

const _unavailableStatus = XposedStatus.unavailable();

const _connectedModule = ModuleState(
  available: true,
  enabled: true,
  featureFlags: <String, bool>{
    FeatureKeys.backTapTorch: true,
    FeatureKeys.volumeUpDoubleClick: true,
    FeatureKeys.themeImport: true,
  },
  doubleClickVolumeUp: 'turn_on_torch',
  backDoubleTap: 'launch_camera',
  backTripleTap: 'screen_shot',
);

const _unavailableModule = ModuleState(
  available: false,
  enabled: false,
  doubleClickVolumeUp: 'launch_camera',
);

class _ReadyCoreGateway implements CoreGateway {
  const _ReadyCoreGateway();

  @override
  Future<CoreSnapshot> initialize() async => const CoreSnapshot(
    ready: true,
    coreVersion: '0.0.1',
    dataSchemaVersion: 1,
  );

  @override
  AppAboutInfo getAboutInfo() => const AppAboutInfo(
    appName: 'HyperDusk',
    appVersion: '0.0.1',
    packageName: 'com.mcxiaochen.hyperdusk',
    architecture: 'arm64-v8a',
    coreVersion: '0.0.1',
    license: 'MIT',
  );
}

class _FailingCoreGateway implements CoreGateway {
  const _FailingCoreGateway();

  @override
  Future<CoreSnapshot> initialize() =>
      Future<CoreSnapshot>.error(StateError('测试故障'));

  @override
  AppAboutInfo getAboutInfo() => throw StateError('测试故障');
}

class _FakeXposedGateway implements XposedGateway {
  _FakeXposedGateway({required this.status, required this.module});

  final XposedStatus status;
  ModuleState module;
  String? lastFeatureKey;
  bool? lastFeatureValue;
  String? lastOpenedSettings;
  String? lastOpenedUrl;
  List<String>? lastRestartScopes;

  @override
  Future<XposedStatus> getStatus() async => status;

  @override
  Future<ModuleState> getModuleState() async => module;

  @override
  Future<bool> setModuleEnabled(bool enabled) async {
    module = module.copyWith(enabled: enabled);
    return true;
  }

  @override
  Future<bool> setFeatureEnabled(String key, bool enabled) async {
    lastFeatureKey = key;
    lastFeatureValue = enabled;
    final next = Map<String, bool>.of(module.featureFlags)..[key] = enabled;
    module = module.copyWith(featureFlags: next);
    return true;
  }

  @override
  Future<RestartScopesResult> restartScopes(List<String> scopes) async {
    lastRestartScopes = scopes;
    return RestartScopesResult(
      ok: true,
      noRoot: false,
      succeeded: scopes,
      failed: const <String>[],
      message: '已重启 ${scopes.length} 个作用域',
    );
  }

  @override
  Future<bool> openSettings(String target) async {
    lastOpenedSettings = target;
    return true;
  }

  @override
  Future<bool> openUrl(String url) async {
    lastOpenedUrl = url;
    return true;
  }
}
