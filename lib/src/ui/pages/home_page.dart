import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/app_meta.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';
import 'package:hyperdusk/src/ui/pages/about_page.dart';
import 'package:hyperdusk/src/ui/pages/category_page.dart';
import 'package:hyperdusk/src/ui/pages/feature_detail_page.dart';
import 'package:hyperdusk/src/ui/pages/module_settings_page.dart';
import 'package:hyperdusk/src/ui/pages/scope_page.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';
import 'package:hyperdusk/src/ui/widgets/status_pill.dart';

/// All-in-One 首页：手机设置风格总控台。
///
/// 布局结构：全局搜索 + 框架与总开关状态卡 + 系统增强大类菜单 + 模块管理入口。
class HomePage extends StatefulWidget {
  const HomePage({required this.controller, super.key});

  final AppController controller;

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
    widget.controller.initialize();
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
              MiuixIconButton(
                onPressed: _refresh,
                child: miuixIconByName(
                  name: 'refresh',
                  fallback: Icons.refresh_rounded,
                  contentDescription: '刷新',
                ),
              ),
              MiuixIconButton(
                onPressed: _openAbout,
                child: miuixIconByName(
                  name: 'info',
                  fallback: Icons.info_outline_rounded,
                  contentDescription: '关于',
                ),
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
        padding: EdgeInsets.fromLTRB(12, insets.top, 12, insets.bottom),
        child: const Center(child: MiuixCircularProgressIndicator()),
      );
    }

    final theme = MiuixTheme.of(context);
    final module = _moduleOf(state);

    return MiuixScrollBehaviorListener(
      behavior: _scrollBehavior,
      child: ListView(
        padding: EdgeInsets.fromLTRB(12, insets.top, 12, insets.bottom + 24),
        children: [
          _buildSearchBar(context, module, theme),
          const SizedBox(height: 12),
          _buildStatusSection(state),
          const SizedBox(height: 16),
          SettingGroupCard(
            title: '系统与功能',
            children: [
              for (final category in FeatureRegistry.categories)
                MiuixArrowPreference(
                  title: category.title,
                  summary: category.summary,
                  startAction: miuixIconByName(
                    name: category.iconName,
                    fallback: category.fallbackIcon,
                  ),
                  endActions: [
                    EndValueText(
                      _categoryStatusLabel(category, module),
                      maxWidth: 96,
                    ),
                  ],
                  onClick: () => _openCategory(category),
                  insideMargin: kSettingRowMargin,
                ),
            ],
          ),
          const SizedBox(height: 16),
          SettingGroupCard(
            title: '模块管理',
            children: [
              MiuixArrowPreference(
                title: '模块设置',
                summary: '全局总开关、配置备份预留与系统跳转',
                startAction: miuixIconByName(
                  name: 'settings',
                  fallback: Icons.settings_rounded,
                ),
                onClick: _openModuleSettings,
                insideMargin: kSettingRowMargin,
              ),
              MiuixArrowPreference(
                title: '作用域与状态',
                summary: '查看 ${module.scopes.length} 个固定作用域的注入状态',
                startAction: miuixIconByName(
                  name: 'extension',
                  fallback: Icons.extension_rounded,
                ),
                endActions: [
                  EndValueText('${module.scopes.length} 项', maxWidth: 80),
                ],
                onClick: _openScopes,
                insideMargin: kSettingRowMargin,
              ),
              MiuixArrowPreference(
                title: '关于 HyperDusk',
                startAction: miuixIconByName(
                  name: 'info',
                  fallback: Icons.info_outline_rounded,
                ),
                endActions: const [EndValueText('v$kAppVersion', maxWidth: 80)],
                onClick: _openAbout,
                insideMargin: kSettingRowMargin,
              ),
              MiuixArrowPreference(
                title: '项目主页',
                startAction: miuixIconByName(
                  name: 'link',
                  fallback: Icons.open_in_new_rounded,
                ),
                onClick: () => widget.controller.openUrl(kProjectHomeUrl),
                insideMargin: kSettingRowMargin,
              ),
            ],
          ),
          const SizedBox(height: 24),
          Center(
            child: MiuixText(
              'HyperDusk v$kAppVersion · MIT',
              style: theme.textStyles.footnote1,
              color: theme.colors.onBackgroundVariant,
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildSearchBar(
    BuildContext context,
    ModuleState module,
    MiuixThemeData theme,
  ) {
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
        label: '搜索模块分类或子功能',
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
      content: _buildSearchResults(context, module, theme),
    );
  }

  Widget _buildSearchResults(
    BuildContext context,
    ModuleState module,
    MiuixThemeData theme,
  ) {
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
            '输入关键词快速定位功能，例如「手电筒」「音量」「系统界面」',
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
            '未找到与「$trimmed」匹配的分类或功能',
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
              title: '匹配子功能',
              children: [
                for (final feature in result.features)
                  MiuixArrowPreference(
                    title: feature.title,
                    summary: '${feature.groupTitle} · ${feature.summary}',
                    startAction: miuixIconByName(
                      name: feature.iconName,
                      fallback: feature.fallbackIcon,
                    ),
                    endActions: [
                      EndValueText(
                        module.isFeatureActive(feature.preferenceKey)
                            ? feature.summaryValueOf(module)
                            : '已停用',
                        maxWidth: 112,
                      ),
                    ],
                    onClick: () => _openFeature(feature),
                    insideMargin: kSettingRowMargin,
                  ),
              ],
            ),
          if (result.features.isNotEmpty && result.categories.isNotEmpty)
            const SizedBox(height: 12),
          if (result.categories.isNotEmpty)
            SettingGroupCard(
              title: '匹配分类',
              children: [
                for (final category in result.categories)
                  MiuixArrowPreference(
                    title: category.title,
                    summary: category.summary,
                    startAction: miuixIconByName(
                      name: category.iconName,
                      fallback: category.fallbackIcon,
                    ),
                    onClick: () => _openCategory(category),
                    insideMargin: kSettingRowMargin,
                  ),
              ],
            ),
        ],
      ),
    );
  }

  Widget _buildStatusSection(AppState state) {
    return switch (state) {
      AppLoading() => const _LoadingCard(),
      AppReady(:final xposed, :final module) => _StatusCard(
        xposed: xposed,
        module: module,
        onToggle: _onToggleModule,
      ),
      AppFailure(:final message) => _FailureCard(
        message: message,
        onRetry: _refresh,
      ),
    };
  }

  String _categoryStatusLabel(BoxCategorySpec category, ModuleState module) {
    if (category.isPlannedOnly) return '规划中';
    final features = FeatureRegistry.featuresForCategory(category.id);
    if (features.isEmpty) return '已就绪';
    final active = FeatureRegistry.activeCountForCategory(category.id, module);
    return '$active/${features.length} 已启用';
  }

  ModuleState _moduleOf(AppState state) {
    return switch (state) {
      AppReady(:final module) => module,
      AppFailure(:final module) => module,
      AppLoading() => const ModuleState.unavailable(),
    };
  }

  Future<void> _onToggleModule(bool enabled) async {
    await widget.controller.setModuleEnabled(enabled);
  }

  void _refresh() {
    widget.controller.initialize(force: true);
  }

  void _openCategory(BoxCategorySpec category) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) =>
            CategoryPage(controller: widget.controller, category: category),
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

  void _openModuleSettings() {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ModuleSettingsPage(controller: widget.controller),
      ),
    );
  }

  void _openScopes() {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ScopePage(controller: widget.controller),
      ),
    );
  }

  void _openAbout() {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => AboutPage(controller: widget.controller),
      ),
    );
  }
}

class _StatusCard extends StatelessWidget {
  const _StatusCard({
    required this.xposed,
    required this.module,
    required this.onToggle,
  });

  final XposedStatus xposed;
  final ModuleState module;
  final ValueChanged<bool> onToggle;

  @override
  Widget build(BuildContext context) {
    return MiuixCard(
      child: Column(
        children: [
          MiuixBasicComponent(
            title: '框架服务',
            summary: _frameworkSummary(xposed),
            startAction: miuixIconByName(
              name: 'extension',
              fallback: Icons.extension_rounded,
            ),
            endActions: [StatusPill(connected: xposed.connected)],
            insideMargin: kSettingRowMargin,
          ),
          const MiuixHorizontalDivider(),
          MiuixSwitchPreference(
            title: '模块总开关',
            summary: _moduleSwitchSummary(module),
            value: module.enabled,
            enabled: module.available,
            onChanged: onToggle,
            insideMargin: kSettingRowMargin,
          ),
        ],
      ),
    );
  }
}

String _frameworkSummary(XposedStatus status) {
  if (!status.connected) return '未连接到 Xposed 框架';
  final name = status.frameworkName ?? 'Xposed';
  final version = status.frameworkVersion;
  final versionText = version == null || version.isEmpty ? '' : ' $version';
  final api = status.apiVersion;
  return '$name$versionText · ${api == null ? 'API 未知' : 'API $api'}';
}

String _moduleSwitchSummary(ModuleState module) {
  if (!module.available) return '框架未连接，无法修改';
  return module.enabled ? '关闭后所有手势与增强功能立即停止响应' : '所有功能已全局停用';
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

class _LoadingCard extends StatelessWidget {
  const _LoadingCard();

  @override
  Widget build(BuildContext context) {
    return const MiuixCard(
      child: SizedBox(
        height: 112,
        child: Center(child: MiuixCircularProgressIndicator()),
      ),
    );
  }
}
