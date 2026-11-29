import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/ui/pages/root_shell_page.dart';
import 'package:hyperdusk/src/ui/widgets/restart_scope_action.dart';

/// 应用根组件。
///
/// MaterialApp 只承担 Navigator / 路由过渡 / `showLicensePage` 等系统路径；
/// 页面主体全部由 `flutter_miuix` 渲染，并在根部挂载全局 [FeedbackMessenger]。
class HyperDuskApp extends StatefulWidget {
  const HyperDuskApp({required this.controller, super.key});

  final AppController controller;

  @override
  State<HyperDuskApp> createState() => _HyperDuskAppState();
}

class _HyperDuskAppState extends State<HyperDuskApp> {
  final MiuixSnackbarHostState _snackbarHostState = MiuixSnackbarHostState();

  @override
  void dispose() {
    _snackbarHostState.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'HyperDusk',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(colorSchemeSeed: const Color(0xFF3482FF)),
      darkTheme: ThemeData(
        colorSchemeSeed: const Color(0xFF3482FF),
        brightness: Brightness.dark,
      ),
      themeMode: ThemeMode.system,
      builder: (context, child) => MiuixThemeController(
        colorSchemeMode: MiuixColorSchemeMode.system,
        child: Material(
          type: MaterialType.transparency,
          child: FeedbackMessenger(
            snackbarHostState: _snackbarHostState,
            child: Stack(
              children: [
                child ?? const SizedBox.shrink(),
                Align(
                  alignment: Alignment.bottomCenter,
                  child: SafeArea(
                    child: Padding(
                      padding: const EdgeInsets.only(bottom: 112),
                      child: MiuixSnackbarHost(state: _snackbarHostState),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
      home: RootShellPage(controller: widget.controller),
    );
  }
}
