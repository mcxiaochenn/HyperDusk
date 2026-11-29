import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/pages/scope_page.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/restart_scope_action.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 设置 Tab：1:1 复刻 HyperCeiler 的「设置」标签页。
class ModuleSettingsPage extends StatefulWidget {
  const ModuleSettingsPage({
    required this.controller,
    required this.bottomNavInset,
    super.key,
  });

  final AppController controller;
  final double bottomNavInset;

  @override
  State<ModuleSettingsPage> createState() => _ModuleSettingsPageState();
}

class _ModuleSettingsPageState extends State<ModuleSettingsPage> {
  late final MiuixExitUntilCollapsedScrollBehavior _scrollBehavior;

  @override
  void initState() {
    super.initState();
    _scrollBehavior = miuixScrollBehavior();
  }

  @override
  void dispose() {
    _scrollBehavior.state.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppState>(
      valueListenable: widget.controller,
      builder: (context, state, _) {
        final module = _moduleOf(state);
        final activeFeatures = FeatureRegistry.activeFeatureCount(
          FeatureRegistry.allFeatures,
          module,
        );

        return MiuixScaffold(
          topBar: MiuixTopAppBar(
            title: '设置',
            largeTitle: '设置',
            subtitle: '模块控制与界面偏好',
            scrollBehavior: _scrollBehavior,
            actions: [
              RestartScopeButton(
                controller: widget.controller,
                scopes: FeatureRegistry.restartableAppScopes,
              ),
            ],
          ),
          content: (insets) => MiuixScrollBehaviorListener(
            behavior: _scrollBehavior,
            child: ListView(
              padding: EdgeInsets.fromLTRB(
                12,
                insets.top,
                12,
                widget.bottomNavInset + 24,
              ),
              children: [
                SettingGroupCard(
                  title: '模块',
                  children: [
                    MiuixSwitchPreference(
                      title: '模块总开关',
                      summary: _moduleSwitchSummary(module),
                      value: module.enabled,
                      enabled: module.available,
                      onChanged: widget.controller.setModuleEnabled,
                      insideMargin: kSettingRowMargin,
                    ),
                    MiuixArrowPreference(
                      title: '作用域与运行状态',
                      summary: '查看框架连接与固定作用域详情',
                      endActions: [
                        EndValueText('${module.scopes.length} 项', maxWidth: 80),
                      ],
                      onClick: () => Navigator.of(context).push(
                        MaterialPageRoute<void>(
                          builder: (_) =>
                              ScopePage(controller: widget.controller),
                        ),
                      ),
                      insideMargin: kSettingRowMargin,
                    ),
                    InfoValueRow(
                      title: '已开启子功能',
                      value:
                          '$activeFeatures / ${FeatureRegistry.allFeatures.length}',
                      maxValueWidth: 100,
                    ),
                  ],
                ),
                const SizedBox(height: 16),
                ValueListenableBuilder<bool>(
                  valueListenable: widget.controller.floatingNavigation,
                  builder: (context, isFloating, _) {
                    return SettingGroupCard(
                      title: '显示',
                      children: [
                        MiuixSwitchPreference(
                          title: '悬浮底部导航栏',
                          summary: '启用 HyperCeiler 风格悬浮胶囊底栏',
                          value: isFloating,
                          onChanged: widget.controller.setFloatingNavigation,
                          insideMargin: kSettingRowMargin,
                        ),
                      ],
                    );
                  },
                ),
                const SizedBox(height: 16),
                SettingGroupCard(
                  title: '系统快捷入口',
                  children: [
                    MiuixArrowPreference(
                      title: '系统无障碍设置',
                      summary: '快速跳转系统设置里的「无障碍」页面',
                      onClick: () =>
                          widget.controller.openSettings('accessibility'),
                      insideMargin: kSettingRowMargin,
                    ),
                    MiuixArrowPreference(
                      title: '刷新模块状态',
                      summary: '重新读取框架服务与系统手势配置',
                      onClick: () => widget.controller.initialize(force: true),
                      insideMargin: kSettingRowMargin,
                    ),
                  ],
                ),
              ],
            ),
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
    return module.enabled ? '关闭后所有手势功能立即停用' : '所有功能已全局停用';
  }
}
