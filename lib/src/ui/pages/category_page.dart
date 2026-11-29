import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/pages/feature_detail_page.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/restart_scope_action.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 二级系统界面分类页（例如「系统设置」）。
///
/// 展示该系统界面下按功能划分的子菜单入口，右上角提供作用域重启按钮。
class CategoryPage extends StatelessWidget {
  const CategoryPage({
    required this.controller,
    required this.category,
    super.key,
  });

  final AppController controller;
  final AppMenuCategory category;

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppState>(
      valueListenable: controller,
      builder: (context, state, _) {
        final module = _moduleOf(state);
        return MiuixScaffold(
          topBar: MiuixSmallTopAppBar(
            title: category.title,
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
                scopes: category.affectedScopes,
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
              SettingGroupCard(
                children: [
                  for (final section in category.sections)
                    MiuixArrowPreference(
                      title: section.title,
                      summary: section.summary,
                      startAction: HyperMenuIconBadge(
                        iconName: section.iconName,
                        fallbackIcon: section.fallbackIcon,
                      ),
                      endActions: [
                        EndValueText(
                          '${FeatureRegistry.activeFeatureCount(section.features, module)}/${section.features.length} 已开启',
                          maxWidth: 96,
                        ),
                      ],
                      onClick: () => Navigator.of(context).push(
                        MaterialPageRoute<void>(
                          builder: (_) => SectionPage(
                            controller: controller,
                            section: section,
                          ),
                        ),
                      ),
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
}

/// 三级子菜单页（例如「系统设置 → 快捷手势」），列出各独立子功能入口。
class SectionPage extends StatelessWidget {
  const SectionPage({
    required this.controller,
    required this.section,
    super.key,
  });

  final AppController controller;
  final AppMenuSection section;

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AppState>(
      valueListenable: controller,
      builder: (context, state, _) {
        final module = _moduleOf(state);
        return MiuixScaffold(
          topBar: MiuixSmallTopAppBar(
            title: section.title,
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
                scopes: section.affectedScopes,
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
              SettingGroupCard(
                children: [
                  for (final feature in section.features)
                    MiuixArrowPreference(
                      title: feature.title,
                      summary: feature.summary,
                      startAction: HyperMenuIconBadge(
                        iconName: feature.iconName,
                        fallbackIcon: feature.fallbackIcon,
                        active: module.isFeatureActive(feature.preferenceKey),
                      ),
                      endActions: [
                        EndValueText(
                          _featureEndText(module, feature),
                          maxWidth: 120,
                        ),
                      ],
                      onClick: () => Navigator.of(context).push(
                        MaterialPageRoute<void>(
                          builder: (_) => FeatureDetailPage(
                            controller: controller,
                            feature: feature,
                          ),
                        ),
                      ),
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

  String _featureEndText(ModuleState module, BoxFeatureSpec feature) {
    if (!module.enabled) return '总开关关闭';
    if (!module.isFeatureEnabled(feature.preferenceKey)) return '已关闭';
    return feature.summaryValueOf(module);
  }

  ModuleState _moduleOf(AppState state) {
    return switch (state) {
      AppReady(:final module) => module,
      AppFailure(:final module) => module,
      AppLoading() => const ModuleState.unavailable(),
    };
  }
}
