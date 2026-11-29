import 'package:flutter/material.dart';
import 'package:flutter_miuix/miuix.dart';
import 'package:hyperdusk/src/core/app_controller.dart';
import 'package:hyperdusk/src/ui/pages/about_page.dart';
import 'package:hyperdusk/src/ui/pages/home_page.dart';
import 'package:hyperdusk/src/ui/pages/module_settings_page.dart';
import 'package:hyperdusk/src/ui/widgets/miuix_icon_by_name.dart';

/// 1:1 复刻 HyperCeiler 三标签底部导航宿主（主页 / 设置 / 关于）。
///
/// 支持在「设置」中切换标准底部导航栏与悬浮胶囊底部导航栏。
class RootShellPage extends StatefulWidget {
  const RootShellPage({required this.controller, super.key});

  final AppController controller;

  @override
  State<RootShellPage> createState() => _RootShellPageState();
}

class _RootShellPageState extends State<RootShellPage> {
  int _currentIndex = 0;
  late final PageController _pageController;

  static const _tabs = <({String label, String icon, IconData fallback})>[
    (label: '主页', icon: 'home', fallback: Icons.home_rounded),
    (label: '设置', icon: 'settings', fallback: Icons.settings_rounded),
    (label: '关于', icon: 'info', fallback: Icons.info_outline_rounded),
  ];

  @override
  void initState() {
    super.initState();
    _pageController = PageController(initialPage: _currentIndex);
    widget.controller.initialize();
  }

  @override
  void dispose() {
    _pageController.dispose();
    super.dispose();
  }

  void _selectTab(int index) {
    if (_currentIndex == index) return;
    setState(() => _currentIndex = index);
    _pageController.animateToPage(
      index,
      duration: const Duration(milliseconds: 260),
      curve: Curves.easeOutCubic,
    );
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<bool>(
      valueListenable: widget.controller.floatingNavigation,
      builder: (context, isFloating, _) {
        return MiuixScaffold(
          bottomBar: isFloating
              ? _buildFloatingNavBar()
              : _buildStandardNavBar(),
          content: (outerInsets) {
            final pages = <Widget>[
              HomePage(
                controller: widget.controller,
                bottomNavInset: outerInsets.bottom,
                onOpenSettingsTab: () => _selectTab(1),
              ),
              ModuleSettingsPage(
                controller: widget.controller,
                bottomNavInset: outerInsets.bottom,
              ),
              AboutPage(
                controller: widget.controller,
                bottomNavInset: outerInsets.bottom,
              ),
            ];
            return PageView(
              controller: _pageController,
              onPageChanged: (index) {
                if (_currentIndex != index) {
                  setState(() => _currentIndex = index);
                }
              },
              children: pages,
            );
          },
        );
      },
    );
  }

  Widget _buildStandardNavBar() {
    return MiuixNavigationBar(
      children: [
        for (var i = 0; i < _tabs.length; i++)
          MiuixNavigationBarItem(
            selected: _currentIndex == i,
            onPressed: () => _selectTab(i),
            icon: miuixIconByName(
              name: _tabs[i].icon,
              fallback: _tabs[i].fallback,
              size: 24,
            ),
            label: _tabs[i].label,
          ),
      ],
    );
  }

  Widget _buildFloatingNavBar() {
    return UnconstrainedBox(
      constrainedAxis: Axis.horizontal,
      child: MiuixFloatingNavigationBar(
        children: [
          for (var i = 0; i < _tabs.length; i++)
            MiuixFloatingNavigationBarItem(
              selected: _currentIndex == i,
              onPressed: () => _selectTab(i),
              icon: miuixIconByName(
                name: _tabs[i].icon,
                fallback: _tabs[i].fallback,
                size: 24,
              ),
              label: _tabs[i].label,
            ),
        ],
      ),
    );
  }
}
