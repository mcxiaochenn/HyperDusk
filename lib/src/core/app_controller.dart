import 'package:flutter/foundation.dart';
import 'package:hyperdusk/src/core/core_gateway.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';

/// 应用页面状态机，封装 Rust 核心、Xposed 框架与模块配置状态。
sealed class AppState {
  const AppState();
}

final class AppLoading extends AppState {
  const AppLoading();
}

final class AppReady extends AppState {
  const AppReady({
    required this.core,
    required this.xposed,
    required this.module,
  });

  final CoreSnapshot core;
  final XposedStatus xposed;
  final ModuleState module;
}

/// Rust 核心不可用时的降级状态：框架与系统设置信息仍保留展示。
final class AppFailure extends AppState {
  const AppFailure({
    required this.message,
    required this.xposed,
    required this.module,
  });

  final String message;
  final XposedStatus xposed;
  final ModuleState module;
}

/// 应用全局状态与交互动作控制器。
class AppController extends ValueNotifier<AppState> {
  AppController({required this.coreGateway, required this.xposedGateway})
    : super(const AppLoading());

  final CoreGateway coreGateway;
  final XposedGateway xposedGateway;

  /// 底部导航栏是否采用 HyperCeiler 风格悬浮胶囊。
  final ValueNotifier<bool> floatingNavigation = ValueNotifier<bool>(false);

  bool _initialized = false;
  bool _disposed = false;

  /// 初始化或强制刷新三方状态（Xposed 服务、模块配置、Rust 核心）。
  Future<void> initialize({bool force = false}) async {
    if (_initialized && !force) return;
    _initialized = true;
    _set(const AppLoading());

    final statusFuture = _readStatus();
    final moduleFuture = _readModuleState();
    final xposed = await statusFuture;
    final module = await moduleFuture;

    try {
      final core = await coreGateway.initialize();
      if (!core.ready) {
        _set(
          AppFailure(
            message: core.error ?? 'Rust 核心未能完成初始化。',
            xposed: xposed,
            module: module,
          ),
        );
        return;
      }
      _set(AppReady(core: core, xposed: xposed, module: module));
    } catch (error) {
      _set(
        AppFailure(
          message: 'Rust 核心不可用：$error',
          xposed: xposed,
          module: module,
        ),
      );
    }
  }

  /// 更新模块总开关状态。
  Future<bool> setModuleEnabled(bool enabled) async {
    try {
      final written = await xposedGateway.setModuleEnabled(enabled);
      if (!written) return false;
      _updateModule((module) => module.copyWith(enabled: enabled));
      return true;
    } catch (_) {
      return false;
    }
  }

  /// 更新单个子功能的独立开关状态。
  Future<bool> setFeatureEnabled(String key, bool enabled) async {
    try {
      final written = await xposedGateway.setFeatureEnabled(key, enabled);
      if (!written) return false;
      _updateModule((module) {
        final nextFlags = Map<String, bool>.of(module.featureFlags)
          ..[key] = enabled;
        return module.copyWith(
          featureFlags: Map<String, bool>.unmodifiable(nextFlags),
        );
      });
      return true;
    } catch (_) {
      return false;
    }
  }

  /// 切换底部导航栏悬浮胶囊样式。
  void setFloatingNavigation(bool floating) {
    if (_disposed) return;
    floatingNavigation.value = floating;
  }

  /// 通过 Root 重启指定作用域列表。
  Future<RestartScopesResult> restartScopes(List<String> scopes) async {
    try {
      return await xposedGateway.restartScopes(scopes);
    } catch (error) {
      return RestartScopesResult(
        ok: false,
        noRoot: false,
        succeeded: const <String>[],
        failed: scopes,
        message: '重启作用域失败：$error',
      );
    }
  }

  /// 跳转系统设置页。
  Future<bool> openSettings(String target) {
    return _safeBool(() => xposedGateway.openSettings(target));
  }

  /// 使用系统浏览器打开外部链接。
  Future<bool> openUrl(String url) {
    return _safeBool(() => xposedGateway.openUrl(url));
  }

  Future<XposedStatus> _readStatus() async {
    try {
      return await xposedGateway.getStatus();
    } catch (error) {
      return XposedStatus.unavailable('读取框架状态失败：$error');
    }
  }

  Future<ModuleState> _readModuleState() async {
    try {
      return await xposedGateway.getModuleState();
    } catch (_) {
      return const ModuleState.unavailable();
    }
  }

  Future<bool> _safeBool(Future<bool> Function() call) async {
    try {
      return await call();
    } catch (_) {
      return false;
    }
  }

  void _updateModule(ModuleState Function(ModuleState module) update) {
    switch (value) {
      case AppReady ready:
        _set(
          AppReady(
            core: ready.core,
            xposed: ready.xposed,
            module: update(ready.module),
          ),
        );
      case AppFailure failure:
        _set(
          AppFailure(
            message: failure.message,
            xposed: failure.xposed,
            module: update(failure.module),
          ),
        );
      case AppLoading():
        break;
    }
  }

  void _set(AppState state) {
    if (_disposed) return;
    value = state;
  }

  @override
  void dispose() {
    _disposed = true;
    floatingNavigation.dispose();
    super.dispose();
  }
}
