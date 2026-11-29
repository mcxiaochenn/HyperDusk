import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/restart_scope_action.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';
import 'package:hyperdusk/src/ui/widgets/status_pill.dart';

/// 作用域与框架运行状态详情页。
class ScopePage extends StatelessWidget {
  const ScopePage({required this.controller, super.key});

  final AppController controller;

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppState>(
      valueListenable: controller,
      builder: (context, state, _) {
        final xposed = switch (state) {
          AppReady(:final xposed) => xposed,
          AppFailure(:final xposed) => xposed,
          AppLoading() => const XposedStatus.unavailable(),
        };
        final module = switch (state) {
          AppReady(:final module) => module,
          AppFailure(:final module) => module,
          AppLoading() => const ModuleState.unavailable(),
        };

        return MiuixScaffold(
          topBar: MiuixSmallTopAppBar(
            title: '作用域与状态',
            navigationIcon: MiuixIconButton(
              onPressed: () => Navigator.of(context).maybePop(),
              child: miuixIconByName(
                name: 'back',
                fallback: Icons.arrow_back_rounded,
                contentDescription: '返回',
              ),
            ),
            actions: [
              RestartScopeButton(controller: controller, scopes: module.scopes),
            ],
          ),
          content: (insets) => ListView(
            padding: EdgeInsets.fromLTRB(
              12,
              insets.top,
              12,
              insets.bottom + 24,
            ),
            children: [
              SettingGroupCard(
                title: '框架连接',
                children: [
                  MiuixBasicComponent(
                    title: '框架服务',
                    summary: _frameworkSummary(xposed),
                    endActions: [StatusPill(connected: xposed.connected)],
                    insideMargin: kSettingRowMargin,
                  ),
                  InfoValueRow(
                    title: 'RemotePreferences',
                    value: module.available ? '可读写' : '不可用',
                    maxValueWidth: 120,
                  ),
                ],
              ),
              const SizedBox(height: 16),
              SettingGroupCard(
                title: '固定作用域（scope.list）',
                children: [
                  for (final scope in module.scopes)
                    MiuixBasicComponent(
                      title: FeatureRegistry.scopeTitle(scope),
                      summary: '${FeatureRegistry.scopeSummary(scope)}\n$scope',
                      endActions: const [EndValueText('已启用', maxWidth: 90)],
                      insideMargin: kSettingRowMargin,
                    ),
                ],
              ),
            ],
          ),
        );
      },
    );
  }

  String _frameworkSummary(XposedStatus status) {
    if (!status.connected) return '未连接到 Xposed 框架';
    final name = status.frameworkName ?? 'Xposed';
    final version = status.frameworkVersion;
    final versionText = version == null || version.isEmpty ? '' : ' $version';
    final api = status.apiVersion;
    return '$name$versionText · ${api == null ? 'API 未知' : 'API $api'}';
  }
}
