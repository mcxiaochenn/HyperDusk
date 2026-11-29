# HyperDusk

[![Verify](https://github.com/mcxiaochenn/HyperDusk/actions/workflows/verify.yml/badge.svg)](https://github.com/mcxiaochenn/HyperDusk/actions/workflows/verify.yml)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/mcxiaochenn/HyperDusk?include_prereleases&sort=semver)](https://github.com/mcxiaochenn/HyperDusk/releases)

面向 **HyperOS 4.0 / Android 17（API 37）** 的独立 [libxposed](https://github.com/libxposed) 模块。它不替换任何系统应用，只是在系统设置「辅助功能 → 快捷手势」里补上两项原生缺失的手势能力。

<p align="center">
  <img src="docs/icon/hyperdusk-icon-1024.png" width="128" alt="HyperDusk icon">
</p>

## 功能

### 背部轻敲 → 手电筒

- 位置：设置 → 辅助功能 → 快捷手势 → 背部轻敲。
- 模块给「轻敲两下 / 轻敲三下」的下拉列表补上系统漏掉的「手电筒」选项；选中后敲击背部即可开关手电筒。
- 手电筒仍由系统执行：`system_server` 侧发出 `miui.intent.action.TOGGLE_TORCH`（`IS_TOGGLE=true`），SystemUI 的 `MiuiFlashlightControllerImpl` 控制 LED，模块不直接碰硬件。
- 系统原本会在开机/切换用户时把背部轻敲上的 `turn_on_torch` 改写成 `none`，模块拦下了这一步，配置能长期保留。

### 快捷手势 → 双击音量上键

- 位置：设置 → 辅助功能 → 快捷手势 → 「双击音量上键」（模块新增的一行）。
- 点进去的二级菜单直接复用「双击电源键」页面，选项与该页保持一致（相机 / 手电筒 / 公交·Mi Pay·门卡 / 小米一指连 / 无操作，具体以系统当前配置为准）。
- 触发条件与系统「双击音量下极速相机」同款：只有**灭屏**（含 AOD）时双击音量上键才执行所选动作，触发前先唤醒屏幕；亮屏（包括锁屏未解锁）不触发；媒体播放 / 通话中不触发。
- 配置存在 `Settings.System` 的 `hyperdusk_double_click_volume_up`，不占用系统原生键位：

```bash
adb shell settings get system hyperdusk_double_click_volume_up
```

### 主题商店 → 允许用户导入自己的主题

- 位置：主题商店 → 我的 → 主题 → 「从SD卡导入」。
- 恢复主题商店从 SD 卡选择 `.mtz` 文件后的本地解包入库流程（修复官方在 `LocalThemeFragment#onActivityResult` 中将 `ImportResourceTask` 的请求码硬编码为 `0` 导致跳过 `ThemeImportManager` 的限制）。
- 仅对**无在线商品 ID（`onlineId` / `productId` / `downloadUrl` 为空且定价为 0，并带本地 `localId` 或本地内容路径）的纯本地 SD 卡导入主题**放行应用前的本地 DRM 校验，避免因空 `productId` 继续向服务器请求 `downloadRights` 而报 `downloadRight|402`；方便个人开发者导入调试自制 `.mtz` 主题。**绝不破解或干预在线商店已有主题（含付费主题）的购买与版权校验**。

## 安装

前提：HyperOS 4.0 / Android 17 真机 + 实现了 libxposed API 102 的框架（LSPosed 2.x / Vector 2.2 等），且框架支持 `system_server` 注入（`PROP_CAP_SYSTEM`）。

1. 从 [Releases](https://github.com/mcxiaochenn/HyperDusk/releases) 下载 `app-release.apk` 安装。release 使用固定签名，后续版本可直接覆盖升级。
2. 在 LSPosed / Vector 里启用 HyperDusk。作用域由模块固定为五项，不需要也不能手动增删：
   - `system`（`system_server`，手势执行）
   - `com.android.settings`（注入探针）
   - `com.android.systemui`（手电筒广播接收）
   - `com.miui.securitycore`（快捷手势页注入）
   - `com.android.thememanager`（主题商店本地 `.mtz` 导入校验绕过）
3. 重启手机，让 `system_server` 与 `com.miui.securitycore` 重新注入。
4. 打开系统设置里的对应入口配置手势。

升级模块 App 后，Hook 代码需要重装 APK + 重启手机（或至少重启对应系统进程）才会生效：`module.prop` 里是 `autoHotReload=false`。

## 模块 App

模块 App 本身不参与注入（libxposed API 101 起的既定行为），界面样式与多级菜单交互 **1:1 参考自 [ReChronoRain/HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)**，基于 [flutter_miuix](https://pub.dev/packages/flutter_miuix) 构建：

- **三标签底部导航**：分为「主页」「设置」「关于」三个主标签页，并支持在「设置」中切换标准底栏与悬浮胶囊底栏；
- **按用户可感知界面归类**：主菜单直接映射手机系统设置结构（`系统设置 → 快捷手势 → 双击音量上键 / 背部轻敲 · 手电筒`），每个子功能拥有独立配置页且不跨菜单重复出现；
- **子功能开关语义**：开关同时控制「系统设置 App 内是否显示该功能入口/选项」以及「系统侧功能是否可用」。首次安装激活后，日常切换子开关无需重启手机；
- **右上角智能重启作用域**：顶栏右上角提供重启作用域按钮（需 Root 权限），根据当前页面影响范围自适应弹窗——单个作用域直接确认/取消，多个作用域提供复选框列表供自由勾选重启。

<p align="center">
  <img src="docs/screenshots/home.png" width="260" alt="首页">
  <img src="docs/screenshots/about.png" width="260" alt="关于">
</p>

<p align="center"><sub>截图来自 Xiaomi 17 Pro（HyperOS 4 / Android 17，深色模式）</sub></p>

## 构建与验证

构建全部交给 CI（[`.github/workflows/verify.yml`](.github/workflows/verify.yml)），本地只做代码修改与静态检查。CI 每次 push 会跑：

1. `flutter_rust_bridge_codegen generate` + `cargo fmt` + `dart format`，生成物与仓库无 diff；
2. Rust：`cargo fmt --check` / `cargo test` / `cargo clippy -D warnings`；
3. Flutter：`flutter analyze` / `flutter test`；
4. legacy 污染符号扫描（禁止旧项目标识符）；
5. debug + release 双 APK 构建；
6. 签名证书 SHA-256 指纹校验（漂移即失败）；
7. APK 结构审计：xposed 三件套、双 ABI 的 `libhyperdusk_core.so`、`scope.list` 必须恰好四行、`java_init.list` 入口类真实存在于 dex。

本机常用命令：

```powershell
flutter pub get
flutter analyze
flutter test
```

打 tag `v*` 时，同一个 workflow 会额外把 release APK 发布到 GitHub Releases。

### 签名

- **debug**：固定使用仓库内的 `android/app/debug.keystore`（别名 `androiddebugkey`），不同次构建签名一致，可直接覆盖安装。
- **release**：keystore 不进仓库。CI 从 GitHub Secrets（`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`）解码到临时目录后交给 Gradle，并校验证书指纹。
- 本地构建 release 时设置 `RELEASE_KEYSTORE_FILE` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD` 即可使用正式签名；未设置时 release 退化为 debug 签名，仅供本地验证。

## 已知限制

- **双击音量上键会同时留下两次音量步进**：检测方式是旁路观察、不吞按键，和系统「双击音量下极速相机」的既有行为一致。
- **背部轻敲只在亮屏时可用**：sensor 由系统在亮屏时注册，模块没有改变这一点。
- **国际版未适配**：国际版「双击电源键」页会直接关闭，因此「双击音量上键」入口只在非国际版注入。
- **依赖 securitycore 内部实现**：部分类名 / 成员被混淆（本版按 securitycore `4.4.4.4-4-260914` 的逆向结果实现），系统升级后 UI 注入可能失效；代码带运行时结构守卫，失效时降级不崩。
- **模块 App 只做状态展示与跳转**：具体手势动作仍在系统设置里配置，不在 App 内改。

## 项目结构

```
lib/
  main.dart                 应用入口与控制器装配
  src/
    app.dart                Miuix 主题根组件与路由
    core/                   状态机、Rust 网关与声明式功能注册表（FeatureRegistry）
    platform/               MethodChannel 原生桥接
    ui/
      format/               系统手势动作名映射
      pages/                首页、二级分类菜单、三级子功能详情页、模块设置、作用域与关于页
      widgets/              通用设置分组卡片、图标与状态组件
rust/                       Rust core（初始化状态、应用信息），经 flutter_rust_bridge 暴露给 UI
android/app/src/main/kotlin/com/mcxiaochen/hyperdusk/
  HyperDuskModule.kt        libxposed 入口，按进程/包名分发
  HyperDuskApplication.kt   XposedService 桥接与 RemotePreferences 读写
  MainActivity.kt           MethodChannel 桥接、系统设置跳转与重启作用域调用
  platform/
    RootShell.kt            通过 su 执行单/多作用域进程重启
  config/                   共享常量（HyperDuskKeys）与跨进程只读配置（HyperDuskPrefs）
  hook/
    core/                   通用 Hook 工具、反射封装与普通进程分发
    systemserver/           system_server：背部轻敲手电筒与双击音量上键执行
    securitycore/           securitycore：快捷手势页注入、双击电源键页复用与背部轻敲选项注入
    thememanager/           thememanager：允许用户从 SD 卡导入并应用自制 .mtz 主题
tools/icon/generate_icon.py 图标生成脚本（Pillow，产物为自适应图标三层）
```

模块边界：

- API：libxposed 102（`minApiVersion=102`、`targetApiVersion=102`、`exceptionMode=protective`、`staticScope=true`、`autoHotReload=false`）
- Java 入口：`com.mcxiaochen.hyperdusk.HyperDuskModule`（`java_init.list` 仅此一行）
- applicationId：`com.mcxiaochen.hyperdusk`；`compileSdk` / `minSdk` / `targetSdk` = 37；ABI：`arm64-v8a`、`x86_64`

## 环境

- Flutter 3.47.1 / Dart 3.13.1
- Rust 1.98.0
- JDK 21+、Android SDK 37、Android NDK 28.2.13676358
- flutter_rust_bridge 2.14.0-beta.2、flutter_miuix 1.3.0

## 致谢

- [ReChronoRain/HyperCeiler](https://github.com/ReChronoRain/HyperCeiler) —— 本项目 App 界面样式、三标签布局与多级菜单交互 1:1 参考了 HyperCeiler 的设计
- [libxposed](https://github.com/libxposed) —— 模块 API 与 service 桥接
- [flutter_miuix](https://github.com/ChuxinNeko/flutter_miuix) —— HyperOS 风格 Flutter 组件库
- [flutter_rust_bridge](https://github.com/fzyzcjy/flutter_rust_bridge) —— Dart ↔ Rust 绑定

第三方组件的完整许可信息见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 和 App 内的「查看开源许可」。

## 许可证

[MIT](LICENSE) © 2026 HyperDusk Contributors
