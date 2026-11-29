import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';

/// 卡片列表行的统一内边距（对标 HyperCeiler Miuix 列表项规范）。
const EdgeInsets kSettingRowMargin = EdgeInsets.symmetric(
  horizontal: 16,
  vertical: 14,
);

/// 统一的「分组标题 + 卡片容器 + 行间分隔线」封装。
class SettingGroupCard extends StatelessWidget {
  const SettingGroupCard({required this.children, this.title, super.key});

  final String? title;
  final List<Widget> children;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (title != null) MiuixSmallTitle(title!),
        MiuixCard(
          child: Column(
            children: [
              for (var index = 0; index < children.length; index++) ...[
                if (index > 0) const MiuixHorizontalDivider(),
                children[index],
              ],
            ],
          ),
        ),
      ],
    );
  }
}

/// HyperCeiler 列表项左侧图标徽章（圆角矩形容器 + 高亮图标）。
class HyperMenuIconBadge extends StatelessWidget {
  const HyperMenuIconBadge({
    required this.iconName,
    required this.fallbackIcon,
    this.active = true,
    this.size = 38,
    super.key,
  });

  final String iconName;
  final IconData fallbackIcon;
  final bool active;
  final double size;

  @override
  Widget build(BuildContext context) {
    final colors = MiuixTheme.of(context).colors;
    return Container(
      width: size,
      height: size,
      alignment: Alignment.center,
      decoration: ShapeDecoration(
        color: active ? colors.secondaryContainer : colors.surfaceContainerHigh,
        shape: const MiuixSquircleBorder(cornerRadius: 11),
      ),
      child: miuixIconByName(
        name: iconName,
        fallback: fallbackIcon,
        size: size * 0.56,
        tint: active ? colors.primary : colors.onSurfaceContainerHigh,
      ),
    );
  }
}

/// 统一的「标题 + 可选摘要 + 行尾只读值」列表行。
class InfoValueRow extends StatelessWidget {
  const InfoValueRow({
    required this.title,
    required this.value,
    this.summary,
    this.startAction,
    this.maxValueWidth = 200,
    super.key,
  });

  final String title;
  final String value;
  final String? summary;
  final Widget? startAction;
  final double maxValueWidth;

  @override
  Widget build(BuildContext context) {
    final theme = MiuixTheme.of(context);
    return MiuixBasicComponent(
      title: title,
      summary: summary,
      startAction: startAction,
      endActions: [
        EndValueText(
          value,
          maxWidth: maxValueWidth,
          color: theme.colors.onSurfaceVariantSummary,
        ),
      ],
      insideMargin: kSettingRowMargin,
    );
  }
}
