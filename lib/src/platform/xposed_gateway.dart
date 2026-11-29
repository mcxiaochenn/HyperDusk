import 'package:flutter/services.dart';
import 'package:hyperdusk/src/ui/format/action_label.dart';

/// 框架连接状态，对应原生 `getXposedStatus`。
class XposedStatus {
  const XposedStatus({
    required this.connected,
    required this.message,
    this.frameworkName,
    this.frameworkVersion,
    this.apiVersion,
  });

  const XposedStatus.unavailable([this.message = '未连接到兼容的 Xposed 框架。'])
    : connected = false,
      frameworkName = null,
      frameworkVersion = null,
      apiVersion = null;

  final bool connected;
  final String message;
  final String? frameworkName;
  final String? frameworkVersion;
  final int? apiVersion;
}

/// 模块固定作用域列表。
const List<String> kModuleScopes = <String>[
  'system',
  'com.android.settings',
  'com.android.systemui',
  'com.miui.securitycore',
  'com.android.thememanager',
];

String? _asString(Object? value) => value is String ? value : null;

Map<String, bool> _parseFeatureFlags(Object? raw) {
  if (raw is! Map) return const <String, bool>{};
  final result = <String, bool>{};
  for (final entry in raw.entries) {
    final key = entry.key;
    final val = entry.value;
    if (key is String && val is bool) {
      result[key] = val;
    }
  }
  return Map<String, bool>.unmodifiable(result);
}

List<String> _parseStringList(Object? raw) {
  if (raw is! List) return const <String>[];
  return raw.whereType<String>().toList(growable: false);
}

/// 重启作用域执行结果，对应原生 `restartScopes`。
class RestartScopesResult {
  const RestartScopesResult({
    required this.ok,
    required this.noRoot,
    required this.succeeded,
    required this.failed,
    required this.message,
  });

  factory RestartScopesResult.fromMap(Map<String, Object?> data) {
    return RestartScopesResult(
      ok: data['ok'] == true,
      noRoot: data['noRoot'] == true,
      succeeded: _parseStringList(data['succeeded']),
      failed: _parseStringList(data['failed']),
      message: _asString(data['message']) ?? '重启作用域操作已完成。',
    );
  }

  final bool ok;
  final bool noRoot;
  final List<String> succeeded;
  final List<String> failed;
  final String message;
}

/// 模块运行时状态，对应 MethodChannel 的 `getModuleState`。
class ModuleState {
  const ModuleState({
    required this.available,
    required this.enabled,
    this.featureFlags = const <String, bool>{},
    this.doubleClickVolumeUp,
    this.backDoubleTap,
    this.backTripleTap,
    this.scopes = kModuleScopes,
  });

  const ModuleState.unavailable()
    : available = false,
      enabled = false,
      featureFlags = const <String, bool>{},
      doubleClickVolumeUp = null,
      backDoubleTap = null,
      backTripleTap = null,
      scopes = kModuleScopes;

  factory ModuleState.fromMap(Map<String, Object?> data) {
    final scopes = _parseStringList(data['scopes']);
    return ModuleState(
      available: data['available'] == true,
      enabled: data['enabled'] == true,
      featureFlags: _parseFeatureFlags(data['features']),
      doubleClickVolumeUp: _asString(data['doubleClickVolumeUp']),
      backDoubleTap: _asString(data['backDoubleTap']),
      backTripleTap: _asString(data['backTripleTap']),
      scopes: scopes.isEmpty ? kModuleScopes : scopes,
    );
  }

  final bool available;
  final bool enabled;
  final Map<String, bool> featureFlags;
  final String? doubleClickVolumeUp;
  final String? backDoubleTap;
  final String? backTripleTap;
  final List<String> scopes;

  bool isFeatureEnabled(String key, {bool defaultValue = true}) =>
      featureFlags[key] ?? defaultValue;

  bool isFeatureActive(String key) => enabled && isFeatureEnabled(key);

  String get doubleClickVolumeUpLabel => actionLabelFor(doubleClickVolumeUp);
  String get backDoubleTapLabel => actionLabelFor(backDoubleTap);
  String get backTripleTapLabel => actionLabelFor(backTripleTap);

  String actionLabelFor(String? function) => actionLabel(function);

  ModuleState copyWith({
    bool? available,
    bool? enabled,
    Map<String, bool>? featureFlags,
    String? doubleClickVolumeUp,
    String? backDoubleTap,
    String? backTripleTap,
    List<String>? scopes,
  }) {
    return ModuleState(
      available: available ?? this.available,
      enabled: enabled ?? this.enabled,
      featureFlags: featureFlags ?? this.featureFlags,
      doubleClickVolumeUp: doubleClickVolumeUp ?? this.doubleClickVolumeUp,
      backDoubleTap: backDoubleTap ?? this.backDoubleTap,
      backTripleTap: backTripleTap ?? this.backTripleTap,
      scopes: scopes ?? this.scopes,
    );
  }
}

/// 原生桥接抽象接口。
abstract interface class XposedGateway {
  Future<XposedStatus> getStatus();

  Future<ModuleState> getModuleState();

  Future<bool> setModuleEnabled(bool enabled);

  Future<bool> setFeatureEnabled(String key, bool enabled);

  Future<RestartScopesResult> restartScopes(List<String> scopes);

  /// [target] 取值：`shortcut` / `backtap` / `accessibility` / `thememanager`。
  Future<bool> openSettings(String target);

  Future<bool> openUrl(String url);
}

/// 基于 MethodChannel 的原生桥接实现，所有平台异常均收敛为安全降级值。
final class MethodChannelXposedGateway implements XposedGateway {
  const MethodChannelXposedGateway();

  static const _channel = MethodChannel('com.mcxiaochen.hyperdusk/xposed');

  @override
  Future<XposedStatus> getStatus() async {
    try {
      final data = await _channel.invokeMapMethod<String, Object?>(
        'getXposedStatus',
      );
      if (data == null || data['connected'] != true) {
        return XposedStatus.unavailable(
          data?['message'] as String? ?? '未连接到兼容的 Xposed 框架。',
        );
      }
      return XposedStatus(
        connected: true,
        message: data['message'] as String? ?? '框架服务已连接。',
        frameworkName: data['frameworkName'] as String?,
        frameworkVersion: data['frameworkVersion'] as String?,
        apiVersion: data['apiVersion'] as int?,
      );
    } on PlatformException catch (error) {
      return XposedStatus.unavailable(error.message ?? '读取框架状态失败。');
    } on MissingPluginException {
      return const XposedStatus.unavailable('当前平台没有 Xposed 状态桥接。');
    } catch (error) {
      return XposedStatus.unavailable('读取框架状态失败：$error');
    }
  }

  @override
  Future<ModuleState> getModuleState() async {
    try {
      final data = await _channel.invokeMapMethod<String, Object?>(
        'getModuleState',
      );
      if (data == null) return const ModuleState.unavailable();
      return ModuleState.fromMap(data);
    } catch (_) {
      return const ModuleState.unavailable();
    }
  }

  @override
  Future<bool> setModuleEnabled(bool enabled) {
    return _invokeBool('setModuleEnabled', <String, Object?>{
      'enabled': enabled,
    });
  }

  @override
  Future<bool> setFeatureEnabled(String key, bool enabled) {
    return _invokeBool('setFeatureEnabled', <String, Object?>{
      'key': key,
      'enabled': enabled,
    });
  }

  @override
  Future<RestartScopesResult> restartScopes(List<String> scopes) async {
    try {
      final data = await _channel.invokeMapMethod<String, Object?>(
        'restartScopes',
        <String, Object?>{'scopes': scopes},
      );
      if (data == null) {
        return RestartScopesResult(
          ok: false,
          noRoot: false,
          succeeded: const <String>[],
          failed: scopes,
          message: '重启作用域无响应，请尝试在管理器中手动重启。',
        );
      }
      return RestartScopesResult.fromMap(data);
    } on MissingPluginException {
      return RestartScopesResult(
        ok: false,
        noRoot: false,
        succeeded: const <String>[],
        failed: scopes,
        message: '当前平台不支持 Root 重启作用域。',
      );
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

  @override
  Future<bool> openSettings(String target) {
    return _invokeBool('openSettings', <String, Object?>{'target': target});
  }

  @override
  Future<bool> openUrl(String url) {
    return _invokeBool('openUrl', <String, Object?>{'url': url});
  }

  Future<bool> _invokeBool(
    String method,
    Map<String, Object?> arguments,
  ) async {
    try {
      return await _channel.invokeMethod<bool>(method, arguments) ?? false;
    } catch (_) {
      return false;
    }
  }
}
