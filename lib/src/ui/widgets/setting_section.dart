import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/ui/widgets/end_value_text.dart';

/// 卡片列表行的统一内边距。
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
    final nonEmpty = children;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (title != null) MiuixSmallTitle(title!),
        MiuixCard(
          child: Column(
            children: [
              for (var index = 0; index < nonEmpty.length; index++) ...[
                if (index > 0) const MiuixHorizontalDivider(),
                nonEmpty[index],
              ],
            ],
          ),
        ),
      ],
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
