import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/core/feature_registry.dart';
import 'package:hyperdusk/src/platform/xposed_gateway.dart';

/// 全局 Miuix Snackbar 消息宿主作用域，供子页面弹窗/重启后提示使用。
class FeedbackMessenger extends InheritedWidget {
  const FeedbackMessenger({
    required this.snackbarHostState,
    required super.child,
    super.key,
  });

  final MiuixSnackbarHostState snackbarHostState;

  static void show(BuildContext context, String message) {
    final scope = context
        .dependOnInheritedWidgetOfExactType<FeedbackMessenger>();
    scope?.snackbarHostState.showSnackbar(message);
  }

  @override
  bool updateShouldNotify(FeedbackMessenger oldWidget) =>
      snackbarHostState != oldWidget.snackbarHostState;
}

/// 顶栏右上角「重启作用域」按钮（1:1 对标 HyperCeiler 顶栏快速重启入口）。
class RestartScopeButton extends StatelessWidget {
  const RestartScopeButton({
    required this.controller,
    required this.scopes,
    super.key,
  });

  final AppController controller;
  final List<String> scopes;

  @override
  Widget build(BuildContext context) {
    return MiuixIconButton(
      onPressed: () => showRestartScopeDialog(
        context,
        controller: controller,
        scopes: scopes,
      ),
      child: const MiuixIcon(
        icon: Icons.restart_alt_rounded,
        contentDescription: '重启作用域',
      ),
    );
  }
}

/// 根据影响的作用域数量自适应弹出确认框或复选框：
/// - 单个作用域：直接确定 / 取消；
/// - 多个作用域：复选框列表由用户自由选择需要重启的作用域。
Future<void> showRestartScopeDialog(
  BuildContext context, {
  required AppController controller,
  required List<String> scopes,
}) async {
  final uniqueScopes = scopes.toSet().toList(growable: false);
  if (uniqueScopes.isEmpty) return;

  final selected = await showGeneralDialog<List<String>>(
    context: context,
    barrierDismissible: true,
    barrierLabel: '关闭重启作用域对话框',
    barrierColor: Colors.black.withValues(alpha: 0.45),
    transitionDuration: const Duration(milliseconds: 220),
    pageBuilder: (dialogContext, _, _) {
      if (uniqueScopes.length == 1) {
        return _SingleScopeConfirmDialog(scope: uniqueScopes.first);
      }
      return _MultiScopeSelectDialog(scopes: uniqueScopes);
    },
  );

  if (selected == null || selected.isEmpty) return;
  final result = await controller.restartScopes(selected);
  if (!context.mounted) return;

  if (result.ok) {
    FeedbackMessenger.show(context, result.message);
  } else {
    await _showRestartErrorDialog(context, result);
  }
}

Future<void> _showRestartErrorDialog(
  BuildContext context,
  RestartScopesResult result,
) {
  return showGeneralDialog<void>(
    context: context,
    barrierDismissible: true,
    barrierLabel: '关闭提示',
    barrierColor: Colors.black.withValues(alpha: 0.45),
    transitionDuration: const Duration(milliseconds: 200),
    pageBuilder: (dialogContext, _, _) {
      final theme = MiuixTheme.of(dialogContext);
      return _MiuixDialogFrame(
        title: result.noRoot ? '需要 Root 权限' : '重启未完成',
        summary: result.message,
        child: Row(
          children: [
            Expanded(
              child: MiuixButton(
                colors: MiuixButtonDefaults.buttonColorsPrimary(dialogContext),
                onPressed: () => Navigator.of(dialogContext).pop(),
                child: MiuixText(
                  '知道了',
                  style: theme.textStyles.button,
                  color: theme.colors.onPrimary,
                ),
              ),
            ),
          ],
        ),
      );
    },
  );
}

class _SingleScopeConfirmDialog extends StatelessWidget {
  const _SingleScopeConfirmDialog({required this.scope});

  final String scope;

  @override
  Widget build(BuildContext context) {
    final theme = MiuixTheme.of(context);
    final scopeTitle = FeatureRegistry.scopeTitle(scope);
    return _MiuixDialogFrame(
      title: '重启作用域',
      summary: '确定要重启「$scopeTitle」吗？\n($scope)',
      child: Row(
        children: [
          Expanded(
            child: MiuixButton(
              onPressed: () => Navigator.of(context).pop(),
              child: MiuixText(
                '取消',
                style: theme.textStyles.button,
                color: theme.colors.onSecondaryVariant,
              ),
            ),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: MiuixButton(
              colors: MiuixButtonDefaults.buttonColorsPrimary(context),
              onPressed: () => Navigator.of(context).pop(<String>[scope]),
              child: MiuixText(
                '确定',
                style: theme.textStyles.button,
                color: theme.colors.onPrimary,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _MultiScopeSelectDialog extends StatefulWidget {
  const _MultiScopeSelectDialog({required this.scopes});

  final List<String> scopes;

  @override
  State<_MultiScopeSelectDialog> createState() =>
      _MultiScopeSelectDialogState();
}

class _MultiScopeSelectDialogState extends State<_MultiScopeSelectDialog> {
  late final Set<String> _selected;

  @override
  void initState() {
    super.initState();
    // 默认仅勾选普通应用作用域；system（软重启）由用户按需主动勾选
    final appDefaults = widget.scopes.where((s) => s != 'system').toSet();
    _selected = appDefaults.isNotEmpty ? appDefaults : widget.scopes.toSet();
  }

  void _toggle(String scope, bool checked) {
    setState(() {
      if (checked) {
        _selected.add(scope);
      } else {
        _selected.remove(scope);
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final theme = MiuixTheme.of(context);
    final orderedSelection = widget.scopes
        .where(_selected.contains)
        .toList(growable: false);

    return _MiuixDialogFrame(
      title: '选择要重启的作用域',
      summary: '勾选开关变更后需要重新加载的系统进程',
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          ConstrainedBox(
            constraints: const BoxConstraints(maxHeight: 280),
            child: SingleChildScrollView(
              child: MiuixCard(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    for (var i = 0; i < widget.scopes.length; i++) ...[
                      if (i > 0) const MiuixHorizontalDivider(),
                      MiuixCheckboxPreference(
                        title: FeatureRegistry.scopeTitle(widget.scopes[i]),
                        summary: widget.scopes[i],
                        value: _selected.contains(widget.scopes[i]),
                        onChanged: (checked) =>
                            _toggle(widget.scopes[i], checked),
                        insideMargin: const EdgeInsets.symmetric(
                          horizontal: 14,
                          vertical: 10,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
          const SizedBox(height: 18),
          Row(
            children: [
              Expanded(
                child: MiuixButton(
                  onPressed: () => Navigator.of(context).pop(),
                  child: MiuixText(
                    '取消',
                    style: theme.textStyles.button,
                    color: theme.colors.onSecondaryVariant,
                  ),
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: MiuixButton(
                  enabled: orderedSelection.isNotEmpty,
                  colors: MiuixButtonDefaults.buttonColorsPrimary(context),
                  onPressed: orderedSelection.isEmpty
                      ? null
                      : () => Navigator.of(context).pop(orderedSelection),
                  child: MiuixText(
                    '确定 (${orderedSelection.length})',
                    style: theme.textStyles.button,
                    color: orderedSelection.isEmpty
                        ? theme.colors.disabledOnPrimaryButton
                        : theme.colors.onPrimary,
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _MiuixDialogFrame extends StatelessWidget {
  const _MiuixDialogFrame({
    required this.title,
    required this.child,
    this.summary,
  });

  final String title;
  final String? summary;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    final theme = MiuixTheme.of(context);
    return SafeArea(
      child: Center(
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 24),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 420),
            child: Material(
              type: MaterialType.transparency,
              child: DecoratedBox(
                decoration: ShapeDecoration(
                  color: theme.colors.background,
                  shape: const MiuixSquircleBorder(cornerRadius: 32),
                ),
                child: Padding(
                  padding: const EdgeInsets.all(24),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      MiuixText(
                        title,
                        style: theme.textStyles.title4,
                        fontWeight: FontWeight.w500,
                        textAlign: TextAlign.center,
                      ),
                      if (summary != null) ...[
                        const SizedBox(height: 10),
                        MiuixText(
                          summary!,
                          style: theme.textStyles.body2,
                          color: theme.colors.onSurfaceSecondary,
                          textAlign: TextAlign.center,
                        ),
                      ],
                      const SizedBox(height: 20),
                      child,
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
