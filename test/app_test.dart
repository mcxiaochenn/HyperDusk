import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hyperdusk/src/app.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/core_gateway.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/format/action_label.dart';
import 'package:hyperdusk/src/ui/pages/about_page.dart';
import 'package:hyperdusk/src/ui/pages/category_page.dart';
import 'package:hyperdusk/src/ui/pages/feature_detail_page.dart';
import 'package:hyperdusk/src/ui/pages/scope_page.dart';

void main() {
  testWidgets('首页展示框架状态、五大系统分类与模块管理入口', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    expect(find.text('已连接'), findsOneWidget);
    expect(find.text('LSPosed 2.2.1 · API 102'), findsOneWidget);
    for (final title in [
      '系统框架',
      '安全核心与快捷手势',
      '系统界面',
      '系统设置',
      '系统桌面与更多应用',
      '模块设置',
      '作用域与状态',
      '关于 HyperDusk',
    ]) {
      expect(find.text(title), findsOneWidget);
    }
    expect(tester.takeException(), isNull);
  });

  testWidgets('多级菜单导航：进入背部轻敲详情页并切换独立子开关', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.text('安全核心与快捷手势'));
    await tester.pumpAndSettle();
    expect(find.byType(CategoryPage), findsOneWidget);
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

    final updatedSwitch = tester.widget<MiuixSwitchPreference>(
      find.byType(MiuixSwitchPreference),
    );
    expect(updatedSwitch.value, isFalse);
    expect(tester.takeException(), isNull);
  });

  testWidgets('多级菜单导航：双击音量上键详情页支持直达系统设置', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.text('安全核心与快捷手势'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('双击音量上键'));
    await tester.pumpAndSettle();

    expect(find.text('当前绑定动作'), findsOneWidget);
    expect(find.text('手电筒'), findsOneWidget);

    await tester.tap(find.text('配置双击音量上键动作'));
    await tester.pumpAndSettle();
    expect(gateway.lastOpenedSettings, 'shortcut');
    expect(tester.takeException(), isNull);
  });

  testWidgets('首页全局搜索可过滤子功能并直达详情页', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.byType(TextField));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), '音量');
    await tester.pumpAndSettle();

    expect(find.text('匹配子功能'), findsOneWidget);
    await tester.tap(find.text('双击音量上键').first);
    await tester.pumpAndSettle();

    expect(find.byType(FeatureDetailPage), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('框架未连接时禁用开关但保留系统设置值展示', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _unavailableStatus,
      module: _unavailableModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    expect(find.text('未连接'), findsOneWidget);
    expect(find.text('框架未连接，无法修改'), findsOneWidget);
    final homeSwitch = tester.widget<MiuixSwitchPreference>(
      find.byType(MiuixSwitchPreference),
    );
    expect(homeSwitch.enabled, isFalse);
    expect(homeSwitch.value, isFalse);

    await tester.tap(find.text('安全核心与快捷手势'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('双击音量上键'));
    await tester.pumpAndSettle();

    expect(find.text('相机'), findsOneWidget);
    final detailSwitch = tester.widget<MiuixSwitchPreference>(
      find.byType(MiuixSwitchPreference),
    );
    expect(detailSwitch.enabled, isFalse);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Rust 初始化失败展示重试按钮，且作用域与菜单仍可用', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _FailingCoreGateway(), xposed: gateway);

    expect(find.text('Rust 核心初始化失败'), findsOneWidget);
    expect(find.text('重试'), findsOneWidget);

    await tester.tap(find.text('作用域与状态'));
    await tester.pumpAndSettle();
    expect(find.byType(ScopePage), findsOneWidget);
    for (final title in ['系统框架', '系统设置', '系统界面', '安全核心']) {
      expect(find.text(title), findsOneWidget);
    }
    expect(tester.takeException(), isNull);
  });

  testWidgets('关于页展示版本、包名与许可证入口', (tester) async {
    final gateway = _FakeXposedGateway(
      status: _connectedStatus,
      module: _connectedModule,
    );
    await _pumpHome(tester, core: const _ReadyCoreGateway(), xposed: gateway);

    await tester.tap(find.text('关于 HyperDusk'));
    await tester.pumpAndSettle();

    expect(find.text('0.0.1'), findsWidgets);
    expect(find.text('com.mcxiaochen.hyperdusk'), findsOneWidget);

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

  group('动作名映射', () {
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

    test('未知值原样返回', () {
      expect(actionLabel('launch_screen_record'), 'launch_screen_record');
    });
  });

  group('ModuleState 与 FeatureRegistry', () {
    test('缺失字段按降级值填充，且正确解析 features map', () {
      final state = ModuleState.fromMap(<String, Object?>{
        'available': true,
        'enabled': true,
        'features': <String, Object?>{
          FeatureKeys.backTapTorch: false,
          FeatureKeys.volumeUpDoubleClick: true,
          'invalid': 'ignored',
        },
      });
      expect(state.available, isTrue);
      expect(state.enabled, isTrue);
      expect(state.isFeatureEnabled(FeatureKeys.backTapTorch), isFalse);
      expect(state.isFeatureActive(FeatureKeys.backTapTorch), isFalse);
      expect(state.isFeatureActive(FeatureKeys.volumeUpDoubleClick), isTrue);
      expect(state.doubleClickVolumeUpLabel, '未设置');
      expect(state.scopes, kModuleScopes);
    });

    test('scopes 只保留字符串项', () {
      final state = ModuleState.fromMap(<String, Object?>{
        'available': false,
        'enabled': false,
        'scopes': <Object?>['system', 42, 'com.android.settings'],
      });
      expect(state.scopes, ['system', 'com.android.settings']);
    });

    test('FeatureRegistry.search 能按关键词检索分类与子功能', () {
      final byTorch = FeatureRegistry.search('手电筒');
      expect(byTorch.features.any((f) => f.id == 'back_tap_torch'), isTrue);

      final bySystemUi = FeatureRegistry.search('systemui');
      expect(
        bySystemUi.categories.any((c) => c.id == BoxCategoryId.systemUi),
        isTrue,
      );
    });
  });
}

Future<void> _pumpHome(
  WidgetTester tester, {
  required CoreGateway core,
  required XposedGateway xposed,
}) async {
  tester.view.physicalSize = const Size(800, 2800);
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
  Future<bool> openSettings(String target) async {
    lastOpenedSettings = target;
    return true;
  }

  @override
  Future<bool> openUrl(String url) async => true;
}
