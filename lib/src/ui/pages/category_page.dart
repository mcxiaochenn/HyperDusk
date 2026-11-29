import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/pages/feature_detail_page.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 一级模块分类对应的二级菜单页。
///
/// 按分组展示该作用域下的子功能入口与规划中的扩展槽位。
class CategoryPage extends StatelessWidget {
  const CategoryPage({
    required this.controller,
    required this.category,
    super.key,
  });

  final AppController controller;
  final BoxCategorySpec category;

  @override
  Widget build(BuildContext context) {
    final features = FeatureRegistry.featuresForCategory(category.id);
    final grouped = _groupFeatures(features);
    final theme = MiuixTheme.of(context);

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
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        miuixIconByName(
                          name: category.iconName,
                          fallback: category.fallbackIcon,
                          size: 22,
                          tint: theme.colors.primary,
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: MiuixText(
                            category.scopePackages.isEmpty
                                ? '尚未接入作用域（规划中）'
                                : category.scopePackages.join(' · '),
                            style: theme.textStyles.footnote1,
                            color: theme.colors.primary,
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 8),
                    MiuixText(
                      category.description,
                      style: theme.textStyles.body2,
                      color: theme.colors.onSurfaceVariantSummary,
                    ),
                  ],
                ),
              ),
              for (final entry in grouped.entries) ...[
                const SizedBox(height: 16),
                SettingGroupCard(
                  title: entry.key,
                  children: [
                    for (final feature in entry.value)
                      MiuixArrowPreference(
                        title: feature.title,
                        summary: feature.summary,
                        startAction: miuixIconByName(
                          name: feature.iconName,
                          fallback: feature.fallbackIcon,
                        ),
                        endActions: [
                          EndValueText(
                            _featureEndText(module, feature),
                            maxWidth: 132,
                          ),
                        ],
                        onClick: () => _openFeature(context, feature),
                        insideMargin: kSettingRowMargin,
                      ),
                  ],
                ),
              ],
              if (category.plannedFeatures.isNotEmpty) ...[
                const SizedBox(height: 16),
                SettingGroupCard(
                  title: category.isPlannedOnly ? '规划功能路线' : '扩展预留',
                  children: [
                    for (final planned in category.plannedFeatures)
                      InfoValueRow(
                        title: planned.title,
                        summary: planned.summary,
                        value: '规划中',
                        maxValueWidth: 80,
                      ),
                  ],
                ),
              ],
            ],
          ),
        );
      },
    );
  }

  Map<String, List<BoxFeatureSpec>> _groupFeatures(
    List<BoxFeatureSpec> features,
  ) {
    final result = <String, List<BoxFeatureSpec>>{};
    for (final feature in features) {
      result
          .putIfAbsent(feature.groupTitle, () => <BoxFeatureSpec>[])
          .add(feature);
    }
    return result;
  }

  String _featureEndText(ModuleState module, BoxFeatureSpec feature) {
    if (!module.enabled) return '总开关关闭';
    if (!module.isFeatureEnabled(feature.preferenceKey)) return '已停用';
    return feature.summaryValueOf(module);
  }

  ModuleState _moduleOf(AppState state) {
    return switch (state) {
      AppReady(:final module) => module,
      AppFailure(:final module) => module,
      AppLoading() => const ModuleState.unavailable(),
    };
  }

  void _openFeature(BuildContext context, BoxFeatureSpec feature) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) =>
            FeatureDetailPage(controller: controller, feature: feature),
      ),
    );
  }
}
