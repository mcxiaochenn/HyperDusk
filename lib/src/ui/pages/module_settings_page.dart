import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/pages/scope_page.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 模块设置二级页：集中管理全局总开关、配置备份预留与系统诊断入口。
class ModuleSettingsPage extends StatelessWidget {
  const ModuleSettingsPage({required this.controller, super.key});

  final AppController controller;

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppState>(
      valueListenable: controller,
      builder: (context, state, _) {
        final module = _moduleOf(state);
        final activeFeatures = FeatureRegistry.features
            .where((f) => module.isFeatureActive(f.preferenceKey))
            .length;

        return MiuixScaffold(
          topBar: MiuixSmallTopAppBar(
            title: '模块设置',
            navigationIcon: MiuixIconButton(
              onPressed: () => Navigator.of(context).maybePop(),
              child: miuixIconByName(
                name: 'back',
                fallback: Icons.arrow_back_rounded,
                contentDescription: '返回',
              ),
            ),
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
                title: '核心开关',
                children: [
                  MiuixSwitchPreference(
                    title: '模块总开关',
                    summary: _moduleSwitchSummary(module),
                    value: module.enabled,
                    enabled: module.available,
                    onChanged: controller.setModuleEnabled,
                    insideMargin: kSettingRowMargin,
                  ),
                  InfoValueRow(
                    title: '已激活子功能',
                    value:
                        '$activeFeatures / ${FeatureRegistry.features.length}',
                    maxValueWidth: 100,
                  ),
                ],
              ),
              const SizedBox(height: 16),
              SettingGroupCard(
                title: '配置与备份',
                children: [
                  MiuixBasicComponent(
                    title: '导出模块配置',
                    summary: '导出全部模块开关与增强配置为备份文件',
                    enabled: false,
                    endActions: const [EndValueText('即将支持', maxWidth: 90)],
                    insideMargin: kSettingRowMargin,
                  ),
                  MiuixBasicComponent(
                    title: '恢复模块配置',
                    summary: '从本地备份文件恢复模块配置',
                    enabled: false,
                    endActions: const [EndValueText('即将支持', maxWidth: 90)],
                    insideMargin: kSettingRowMargin,
                  ),
                ],
              ),
              const SizedBox(height: 16),
              SettingGroupCard(
                title: '系统与诊断',
                children: [
                  MiuixArrowPreference(
                    title: '作用域与运行状态',
                    summary: '查看全部作用域进程及注入职责',
                    onClick: () => Navigator.of(context).push(
                      MaterialPageRoute<void>(
                        builder: (_) => ScopePage(controller: controller),
                      ),
                    ),
                    insideMargin: kSettingRowMargin,
                  ),
                  MiuixArrowPreference(
                    title: '系统无障碍设置',
                    summary: '打开系统设置里的「无障碍」页面',
                    onClick: () => controller.openSettings('accessibility'),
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

  ModuleState _moduleOf(AppState state) {
    return switch (state) {
      AppReady(:final module) => module,
      AppFailure(:final module) => module,
      AppLoading() => const ModuleState.unavailable(),
    };
  }

  String _moduleSwitchSummary(ModuleState module) {
    if (!module.available) return '框架未连接，无法修改';
    return module.enabled ? '关闭后所有子功能立即停止响应' : '模块处于全局停用状态';
  }
}
