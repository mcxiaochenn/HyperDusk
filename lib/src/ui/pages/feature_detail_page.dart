import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/restart_scope_action.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 四级独立子功能配置页。
///
/// 子功能开关决定「系统设置 App 侧是否显示入口/选项」以及「该功能在系统侧是否可用」；
/// 顶栏右上角提供针对当前子功能影响作用域的智能重启按钮。
class FeatureDetailPage extends StatelessWidget {
  const FeatureDetailPage({
    required this.controller,
    required this.feature,
    super.key,
  });

  final AppController controller;
  final BoxFeatureSpec feature;

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppState>(
      valueListenable: controller,
      builder: (context, state, _) {
        final module = _moduleOf(state);
        final featureEnabled = module.isFeatureEnabled(feature.preferenceKey);
        final canToggle = module.available && module.enabled;
        final theme = MiuixTheme.of(context);

        return MiuixScaffold(
          topBar: MiuixSmallTopAppBar(
            title: feature.title,
            navigationIcon: MiuixIconButton(
              onPressed: () => Navigator.of(context).maybePop(),
              child: miuixIconByName(
                name: 'back',
                fallback: Icons.arrow_back_rounded,
                contentDescription: '返回',
              ),
            ),
            actions: [
              RestartScopeButton(
                controller: controller,
                scopes: feature.affectedScopes,
              ),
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
              MiuixCard(
                insideMargin: const EdgeInsets.all(16),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    HyperMenuIconBadge(
                      iconName: feature.iconName,
                      fallbackIcon: feature.fallbackIcon,
                      active: module.isFeatureActive(feature.preferenceKey),
                      size: 42,
                    ),
                    const SizedBox(width: 14),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          MiuixText(
                            feature.title,
                            style: theme.textStyles.headline1,
                          ),
                          const SizedBox(height: 6),
                          MiuixText(
                            feature.description,
                            style: theme.textStyles.body2,
                            color: theme.colors.onSurfaceVariantSummary,
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 16),
              SettingGroupCard(
                title: '功能开关',
                children: [
                  MiuixSwitchPreference(
                    title: '启用「${feature.title}」',
                    summary: _switchSummary(module, featureEnabled),
                    value: featureEnabled,
                    enabled: canToggle,
                    onChanged: (next) => controller.setFeatureEnabled(
                      feature.preferenceKey,
                      next,
                    ),
                    insideMargin: kSettingRowMargin,
                  ),
                ],
              ),
              const SizedBox(height: 16),
              SettingGroupCard(
                title: '当前配置',
                children: [
                  for (final line in feature.settingLines)
                    InfoValueRow(
                      title: line.title,
                      value: line.valueOf(module),
                      maxValueWidth: 180,
                    ),
                  MiuixArrowPreference(
                    title: feature.settingsActionTitle,
                    summary: feature.settingsActionSummary,
                    onClick: () =>
                        controller.openSettings(feature.settingsTarget),
                    insideMargin: kSettingRowMargin,
                  ),
                ],
              ),
              const SizedBox(height: 16),
              SettingGroupCard(
                title: '生效说明',
                children: [
                  InfoValueRow(
                    title: '界面作用域',
                    value: feature.affectedScopes.join(' · '),
                    maxValueWidth: 220,
                  ),
                  for (final hint in feature.runtimeHints)
                    MiuixBasicComponent(
                      title: hint,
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

  String _switchSummary(ModuleState module, bool featureEnabled) {
    if (!module.available) return '框架未连接，无法修改';
    if (!module.enabled) return '模块总开关已关闭，请先开启总开关';
    return featureEnabled
        ? '已开启：重启设置作用域后将在系统设置中显示并可用'
        : '已关闭：重启设置作用域后系统设置中将隐藏，且功能停用';
  }
}
