import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 独立子功能设置页（三级菜单）。
///
/// 对标手机系统设置里的单个子功能配置页：提供独立开关、当前系统配置值展示、
/// 系统设置直达入口以及作用域/运行限制说明。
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
                    miuixIconByName(
                      name: feature.iconName,
                      fallback: feature.fallbackIcon,
                      size: 28,
                      tint: theme.colors.primary,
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
                title: '功能控制',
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
                title: '运行说明',
                children: [
                  InfoValueRow(
                    title: '涉及作用域',
                    value: feature.scopePackages
                        .map(FeatureRegistry.scopeTitle)
                        .join(' · '),
                    maxValueWidth: 220,
                  ),
                  InfoValueRow(
                    title: '生效方式',
                    value: feature.requiresScopeRestartForUi
                        ? '执行即时 · UI 需重进'
                        : '实时生效',
                    maxValueWidth: 160,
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
    return featureEnabled ? '已启用，系统侧将按配置响应' : '已停用，保留现有系统设置值';
  }
}
