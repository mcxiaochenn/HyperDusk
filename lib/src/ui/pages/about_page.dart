import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/app_meta.dart';
import 'package:hyperdusk/src/core/core_gateway.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';
import 'package:hyperdusk/src/ui/widgets/setting_section.dart';

/// 关于页：品牌卡、应用与 Rust 核心运行信息、开源许可与项目入口。
class AboutPage extends StatelessWidget {
  const AboutPage({required this.controller, super.key});

  final AppController controller;

  @override
  Widget build(BuildContext context) {
    final theme = MiuixTheme.of(context);
    final info = _readAboutInfo();
    return MiuixScaffold(
      topBar: MiuixSmallTopAppBar(
        title: '关于',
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
        padding: EdgeInsets.fromLTRB(12, insets.top, 12, insets.bottom + 24),
        children: [
          _BrandCard(theme: theme),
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
              InfoValueRow(title: 'Rust 核心', value: info?.coreVersion ?? '不可用'),
              InfoValueRow(title: 'Rust 数据版本', value: _rustDataVersion()),
              const InfoValueRow(title: '平台', value: kAppPlatformSummary),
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
                onClick: () => controller.openUrl(kProjectHomeUrl),
                insideMargin: kSettingRowMargin,
              ),
              MiuixArrowPreference(
                title: '问题反馈',
                onClick: () => controller.openUrl(kProjectIssuesUrl),
                insideMargin: kSettingRowMargin,
              ),
            ],
          ),
        ],
      ),
    );
  }

  AppAboutInfo? _readAboutInfo() {
    try {
      return controller.coreGateway.getAboutInfo();
    } catch (_) {
      return null;
    }
  }

  String _rustDataVersion() {
    return switch (controller.value) {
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

class _BrandCard extends StatelessWidget {
  const _BrandCard({required this.theme});

  final MiuixThemeData theme;

  static const double _iconSize = 88;

  @override
  Widget build(BuildContext context) {
    return MiuixCard(
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 24),
        child: Column(
          children: [
            _buildIcon(),
            const SizedBox(height: 16),
            MiuixText('HyperDusk', style: theme.textStyles.title2),
            const SizedBox(height: 6),
            MiuixText(
              'HyperOS 4 / Android 17 All-in-One 系统增强模块',
              style: theme.textStyles.body2,
              color: theme.colors.onSurfaceVariantSummary,
              textAlign: TextAlign.center,
            ),
            const SizedBox(height: 4),
            MiuixText(
              'v$kAppVersion',
              style: theme.textStyles.footnote1,
              color: theme.colors.onBackgroundVariant,
            ),
          ],
        ),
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
