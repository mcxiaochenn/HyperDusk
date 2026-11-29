import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/app_meta.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/pages/category_page.dart';
import 'package:hyperdusk/src/ui/pages/feature_detail_page.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/restart_scope_action.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';
import 'package:hyperdusk/src/ui/widgets/status_pill.dart';

/// 主页 Tab：1:1 复刻 HyperCeiler 风格。
///
/// 布局结构：大标题 + 右上角重启作用域按钮 + 全局搜索栏 + 状态横幅卡 + 系统界面分类列表。
class HomePage extends StatefulWidget {
  const HomePage({
    required this.controller,
    required this.bottomNavInset,
    required this.onOpenSettingsTab,
    super.key,
  });

  final AppController controller;
  final double bottomNavInset;
  final VoidCallback onOpenSettingsTab;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  late final MiuixExitUntilCollapsedScrollBehavior _scrollBehavior;
  String _query = '';
  bool _searchExpanded = false;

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
        return MiuixScaffold(
          topBar: MiuixTopAppBar(
            title: 'HyperDusk',
            largeTitle: 'HyperDusk',
            subtitle: kAppSubtitle,
            scrollBehavior: _scrollBehavior,
            actions: [
              RestartScopeButton(
                controller: widget.controller,
                scopes: FeatureRegistry.restartableAppScopes,
              ),
            ],
          ),
          content: (insets) => _buildContent(context, state, insets),
        );
      },
    );
  }

  Widget _buildContent(
    BuildContext context,
    AppState state,
    EdgeInsets insets,
  ) {
    if (state is AppLoading) {
      return Padding(
        padding: EdgeInsets.fromLTRB(12, insets.top, 12, widget.bottomNavInset),
        child: const Center(child: MiuixCircularProgressIndicator()),
      );
    }

    final theme = MiuixTheme.of(context);
    final module = _moduleOf(state);

    return MiuixScrollBehaviorListener(
      behavior: _scrollBehavior,
      child: ListView(
        padding: EdgeInsets.fromLTRB(
          12,
          insets.top,
          12,
          widget.bottomNavInset + 24,
        ),
        children: [
          _buildSearchBar(module, theme),
          const SizedBox(height: 12),
          _buildBannerSection(state),
          const SizedBox(height: 16),
          SettingGroupCard(
            children: [
              for (final category in FeatureRegistry.categories)
                MiuixArrowPreference(
                  title: category.title,
                  summary: category.summary,
                  startAction: HyperMenuIconBadge(
                    iconName: category.iconName,
                    fallbackIcon: category.fallbackIcon,
                  ),
                  endActions: [
                    EndValueText(
                      _categoryCountLabel(category, module),
                      maxWidth: 96,
                    ),
                  ],
                  onClick: () => _openCategory(category),
                  insideMargin: kSettingRowMargin,
                ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildSearchBar(ModuleState module, MiuixThemeData theme) {
    return MiuixSearchBar(
      insideMargin: EdgeInsets.zero,
      expanded: _searchExpanded,
      onExpandedChange: (expanded) {
        setState(() {
          _searchExpanded = expanded;
          if (!expanded) _query = '';
        });
      },
      inputField: MiuixInputField(
        query: _query,
        label: '搜索功能',
        expanded: _searchExpanded,
        onQueryChange: (value) => setState(() => _query = value),
        onSearch: (_) {},
        onExpandedChange: (expanded) {
          setState(() => _searchExpanded = expanded);
        },
      ),
      outsideEndAction: Padding(
        padding: const EdgeInsets.only(left: 12),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: () => setState(() {
            _searchExpanded = false;
            _query = '';
          }),
          child: MiuixText(
            '取消',
            style: theme.textStyles.body1,
            color: theme.colors.primary,
          ),
        ),
      ),
      content: _buildSearchResults(module, theme),
    );
  }

  Widget _buildSearchResults(ModuleState module, MiuixThemeData theme) {
    final trimmed = _query.trim();
    if (trimmed.isEmpty) {
      return Padding(
        padding: const EdgeInsets.only(top: 10),
        child: MiuixCard(
          insideMargin: const EdgeInsets.symmetric(
            horizontal: 16,
            vertical: 14,
          ),
          child: MiuixText(
            '输入关键词搜索，如「快捷手势」「音量」「手电筒」',
            style: theme.textStyles.body2,
            color: theme.colors.onSurfaceVariantSummary,
          ),
        ),
      );
    }

    final result = FeatureRegistry.search(trimmed);
    if (result.isEmpty) {
      return Padding(
        padding: const EdgeInsets.only(top: 10),
        child: MiuixCard(
          insideMargin: const EdgeInsets.symmetric(
            horizontal: 16,
            vertical: 14,
          ),
          child: MiuixText(
            '未找到与「$trimmed」匹配的功能',
            style: theme.textStyles.body2,
            color: theme.colors.onSurfaceVariantSummary,
          ),
        ),
      );
    }

    return Padding(
      padding: const EdgeInsets.only(top: 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (result.features.isNotEmpty)
            SettingGroupCard(
              title: '功能项',
              children: [
                for (final feature in result.features)
                  MiuixArrowPreference(
                    title: feature.title,
                    summary:
                        '${feature.categoryTitle} · ${feature.sectionTitle}',
                    startAction: HyperMenuIconBadge(
                      iconName: feature.iconName,
                      fallbackIcon: feature.fallbackIcon,
                      size: 34,
                    ),
                    endActions: [
                      EndValueText(
                        module.isFeatureActive(feature.preferenceKey)
                            ? feature.summaryValueOf(module)
                            : '已关闭',
                        maxWidth: 112,
                      ),
                    ],
                    onClick: () => _openFeature(feature),
                    insideMargin: kSettingRowMargin,
                  ),
              ],
            ),
          if (result.features.isNotEmpty && result.sections.isNotEmpty)
            const SizedBox(height: 12),
          if (result.sections.isNotEmpty)
            SettingGroupCard(
              title: '设置分组',
              children: [
                for (final section in result.sections)
                  MiuixArrowPreference(
                    title: section.title,
                    summary: section.summary,
                    startAction: HyperMenuIconBadge(
                      iconName: section.iconName,
                      fallbackIcon: section.fallbackIcon,
                      size: 34,
                    ),
                    onClick: () => _openSection(section),
                    insideMargin: kSettingRowMargin,
                  ),
              ],
            ),
        ],
      ),
    );
  }

  Widget _buildBannerSection(AppState state) {
    return switch (state) {
      AppLoading() => const SizedBox.shrink(),
      AppReady(:final xposed, :final module) => _HyperStatusBanner(
        xposed: xposed,
        module: module,
        onTap: widget.onOpenSettingsTab,
      ),
      AppFailure(:final message) => _FailureCard(
        message: message,
        onRetry: () => widget.controller.initialize(force: true),
      ),
    };
  }

  String _categoryCountLabel(AppMenuCategory category, ModuleState module) {
    final features = category.allFeatures;
    final active = FeatureRegistry.activeFeatureCount(features, module);
    return '$active/${features.length} 已开启';
  }

  ModuleState _moduleOf(AppState state) {
    return switch (state) {
      AppReady(:final module) => module,
      AppFailure(:final module) => module,
      AppLoading() => const ModuleState.unavailable(),
    };
  }

  void _openCategory(AppMenuCategory category) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) =>
            CategoryPage(controller: widget.controller, category: category),
      ),
    );
  }

  void _openSection(AppMenuSection section) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) =>
            SectionPage(controller: widget.controller, section: section),
      ),
    );
  }

  void _openFeature(BoxFeatureSpec feature) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) =>
            FeatureDetailPage(controller: widget.controller, feature: feature),
      ),
    );
  }
}

/// 1:1 对标 HyperCeiler `settings_banner_main_layout` 的首页状态横幅。
class _HyperStatusBanner extends StatelessWidget {
  const _HyperStatusBanner({
    required this.xposed,
    required this.module,
    required this.onTap,
  });

  final XposedStatus xposed;
  final ModuleState module;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final active = xposed.connected && module.enabled;
    final title = !xposed.connected
        ? '未连接到 Xposed 框架'
        : (module.enabled ? '模块已激活' : '模块总开关已关闭');
    final summary = !xposed.connected
        ? '请在框架管理器中启用模块并重启相关作用域'
        : '${xposed.frameworkName ?? 'Xposed'}'
              '${xposed.frameworkVersion?.isNotEmpty == true ? ' ${xposed.frameworkVersion}' : ''}'
              ' · API ${xposed.apiVersion ?? '?'}';

    return MiuixCard(
      child: MiuixBasicComponent(
        title: title,
        summary: summary,
        startAction: HyperMenuIconBadge(
          iconName: 'extension',
          fallbackIcon: xposed.connected
              ? Icons.verified_rounded
              : Icons.error_outline_rounded,
          active: active,
          size: 40,
        ),
        endActions: [StatusPill(connected: xposed.connected)],
        onClick: onTap,
        insideMargin: const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
      ),
    );
  }
}

class _FailureCard extends StatelessWidget {
  const _FailureCard({required this.message, required this.onRetry});

  final String message;
  final VoidCallback onRetry;

  @override
  Widget build(BuildContext context) {
    final theme = MiuixTheme.of(context);
    final colors = theme.colors;
    return MiuixCard(
      insideMargin: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              MiuixIcon(
                icon: Icons.error_outline_rounded,
                size: 22,
                tint: colors.error,
              ),
              const SizedBox(width: 8),
              MiuixText('Rust 核心初始化失败', style: theme.textStyles.headline1),
            ],
          ),
          const SizedBox(height: 8),
          MiuixText(
            message,
            style: theme.textStyles.body2,
            color: colors.error,
          ),
          const SizedBox(height: 16),
          MiuixButton(onPressed: onRetry, child: const MiuixText('重试')),
        ],
      ),
    );
  }
}
