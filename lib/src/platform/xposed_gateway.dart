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

/// 模块固定作用域列表，顺序决定作用域页面与概览展示顺序。
const List<String> kModuleScopes = <String>[
  'system',
  'com.android.settings',
  'com.android.systemui',
  'com.miui.securitycore',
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
    final rawScopes = data['scopes'];
    final scopes = rawScopes is List
        ? rawScopes.whereType<String>().toList(growable: false)
        : const <String>[];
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

  /// 读取单个子功能的独立开关值（未返回时按默认开启处理）。
  bool isFeatureEnabled(String key, {bool defaultValue = true}) =>
      featureFlags[key] ?? defaultValue;

  /// 判断子功能在运行时是否有效启用（受总开关与子开关双重控制）。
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

  /// [target] 取值：`shortcut` / `backtap` / `accessibility`。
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
