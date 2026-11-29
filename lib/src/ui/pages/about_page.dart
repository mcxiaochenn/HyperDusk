import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/app_meta.dart';
import 'package:hyperdusk/src/core/core_gateway.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 关于 Tab：1:1 复刻 HyperCeiler `app_version_card` + `prefs_about` 布局。
class AboutPage extends StatefulWidget {
  const AboutPage({
    required this.controller,
    required this.bottomNavInset,
    super.key,
  });

  final AppController controller;
  final double bottomNavInset;

  @override
  State<AboutPage> createState() => _AboutPageState();
}

class _AboutPageState extends State<AboutPage> {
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
    final theme = MiuixTheme.of(context);
    final info = _readAboutInfo();
    return MiuixScaffold(
      topBar: MiuixTopAppBar(
        title: '关于',
        largeTitle: '关于',
        subtitle: 'HyperDusk',
        scrollBehavior: _scrollBehavior,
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
            _VersionHeaderCard(theme: theme),
            const SizedBox(height: 16),
            SettingGroupCard(
              title: '界面样式来源与鸣谢',
              children: [
                MiuixArrowPreference(
                  title: 'HyperCeiler',
                  summary: 'App 界面样式、排版与交互结构 1:1 参考 ReChronoRain/HyperCeiler',
                  endActions: const [EndValueText('GitHub', maxWidth: 80)],
                  onClick: () => widget.controller.openUrl(kHyperCeilerUrl),
                  insideMargin: kSettingRowMargin,
                ),
              ],
            ),
            const SizedBox(height: 16),
            SettingGroupCard(
              title: '应用信息',
              children: [
                const InfoValueRow(title: '版本', value: kAppVersion),
                InfoValueRow(
                  title: '包名',
                  value: info?.packageName ?? 'com.mcxiaochen.hyperdusk',
                  maxValueWidth: 220,
                ),
                InfoValueRow(
                  title: 'Rust 核心',
                  value: info?.coreVersion ?? '不可用',
                ),
                InfoValueRow(title: 'Rust 数据版本', value: _rustDataVersion()),
                InfoValueRow(title: '许可证', value: info?.license ?? 'MIT'),
              ],
            ),
            const SizedBox(height: 16),
            SettingGroupCard(
              title: '项目',
              children: [
                MiuixArrowPreference(
                  title: '查看开源许可',
                  onClick: () => _showLicenses(context),
                  insideMargin: kSettingRowMargin,
                ),
                MiuixArrowPreference(
                  title: '项目主页',
                  onClick: () => widget.controller.openUrl(kProjectHomeUrl),
                  insideMargin: kSettingRowMargin,
                ),
                MiuixArrowPreference(
                  title: '问题反馈',
                  onClick: () => widget.controller.openUrl(kProjectIssuesUrl),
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
      ),
    );
  }

  AppAboutInfo? _readAboutInfo() {
    try {
      return widget.controller.coreGateway.getAboutInfo();
    } catch (_) {
      return null;
    }
  }

  String _rustDataVersion() {
    return switch (widget.controller.value) {
      AppReady(:final core) => '${core.dataSchemaVersion}',
      AppFailure() => '不可用',
      AppLoading() => '不可用',
    };
  }

  void _showLicenses(BuildContext context) {
    showLicensePage(
      context: context,
      applicationName: 'HyperDusk',
      applicationVersion: kAppVersion,
      applicationLegalese: '© 2026 HyperDusk Contributors · MIT',
    );
  }
}

/// 1:1 对标 HyperCeiler `app_version_card.xml` 的品牌与版本展示区。
class _VersionHeaderCard extends StatelessWidget {
  const _VersionHeaderCard({required this.theme});

  final MiuixThemeData theme;

  static const double _iconSize = 90;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 12),
      child: Column(
        children: [
          _buildIcon(),
          const SizedBox(height: 18),
          MiuixText('HyperDusk', style: theme.textStyles.title2),
          const SizedBox(height: 6),
          MiuixText(
            'v$kAppVersion',
            style: theme.textStyles.body2,
            color: theme.colors.onSurfaceVariantSummary,
          ),
          const SizedBox(height: 18),
          Container(
            constraints: const BoxConstraints(minWidth: 220, minHeight: 46),
            padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 12),
            decoration: ShapeDecoration(
              color: theme.colors.surfaceContainer,
              shape: const MiuixSquircleBorder(cornerRadius: 24),
            ),
            child: MiuixText(
              kAppPlatformSummary,
              style: theme.textStyles.headline1,
              textAlign: TextAlign.center,
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildIcon() {
    return ClipPath(
      clipper: ShapeBorderClipper(
        shape: const MiuixSquircleBorder(cornerRadius: 22),
      ),
      child: Image.asset(
        'assets/branding/app_icon.png',
        width: _iconSize,
        height: _iconSize,
        fit: BoxFit.cover,
        errorBuilder: (context, error, stackTrace) => _fallbackIcon(),
      ),
    );
  }

  Widget _fallbackIcon() {
    return Container(
      width: _iconSize,
      height: _iconSize,
      alignment: Alignment.center,
      decoration: ShapeDecoration(
        color: theme.colors.secondaryContainer,
        shape: const MiuixSquircleBorder(cornerRadius: 22),
      ),
      child: MiuixIcon(
        icon: Icons.nights_stay_rounded,
        size: 44,
        tint: theme.colors.primary,
      ),
    );
  }
}
