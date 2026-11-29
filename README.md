# HyperDusk

[![Verify](https://github.com/mcxiaochenn/HyperDusk/actions/workflows/verify.yml/badge.svg)](https://github.com/mcxiaochenn/HyperDusk/actions/workflows/verify.yml)
[![License](https://img.shields.io/badge/license-AGPL--3.0-blue.svg)](LICENSE)

面向 **HyperOS 4.0 / Android 17（API 37）** 的 libxposed 模块：在系统设置「辅助功能 → 快捷手势」里补两项原生缺失的手势能力，并放行主题商店的本地 `.mtz` 导入。

模块 UI 与偏好设置基础设施 fork 自 [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)（AGPL-3.0，pin 在 `NOTICE` 里），本仓库只保留下面三项功能，上游其余功能均已裁掉。

## 功能

### 背部轻敲 → 手电筒
- 位置：设置 → 辅助功能 → 快捷手势 → 背部轻敲。
- 给「轻敲两下 / 轻敲三下」补上系统漏掉的「手电筒」选项；手电筒仍由系统执行（`miui.intent.action.TOGGLE_TORCH`），模块不直接碰硬件。
- 系统原本会在开机/切换用户时把背部轻敲的 `turn_on_torch` 改写为 `none`，模块拦下这一步。

### 快捷手势 → 双击音量上键
- 位置：设置 → 辅助功能 → 快捷手势 →「双击音量上键」（模块新增的一行）。
- 二级菜单复用「双击电源键」页面，选项与其保持一致。
- 只有灭屏（含 AOD）时双击才触发，触发前先亮屏；亮屏、通话、媒体播放均不触发。
- 配置存在 `Settings.System` 的 `hyperdusk_double_click_volume_up`。

### 主题商店 → 允许用户导入自己的主题
- 位置：主题商店 → 我的 → 主题 →「从SD卡导入」。
- 恢复 `.mtz` 的本地解包入库流程，并只对**无在线商品 ID 的纯本地导入主题**放行应用前校验（修掉空 `productId` 请求 `downloadRights` 导致的 `downloadRight|402`）。
- 不破解、不干预在线商店已有资源（含付费主题）。

## 安装

前提：HyperOS 4.0 / Android 17 真机 + 实现了 libxposed API 102 的框架（LSPosed 2.x / Vector 2.2 等），且支持 `system_server` 注入。

1. 从 [Releases](https://github.com/mcxiaochenn/HyperDusk/releases) 下载 `app-release.apk` 安装（release 使用固定签名，可直接覆盖升级）。
2. 在 LSPosed / Vector 里启用 HyperDusk。作用域由模块固定为五项：`system`、`com.android.settings`、`com.android.systemui`、`com.miui.securitycore`、`com.android.thememanager`。
3. 重启手机，让 `system_server` 与 `com.miui.securitycore` 重新注入。
4. 打开系统设置里的对应入口配置手势。

## 构建

构建全部交给 CI（[.github/workflows/verify.yml](.github/workflows/verify.yml)），本地不跑 Gradle 编译。CI 每次 push 会：

1. JDK 25 + Gradle 9.7.1 + AGP 9.5.1 构建 debug / release 双 APK；
2. 校验签名证书 SHA-256 指纹（漂移即失败）；
3. 审计 APK：xposed 三件套、`scope.list` 恰好五行、`java_init.list` 入口类真实存在于 dex、无 Flutter/native 残留、无上游包名泄漏。

`fan.miuix` 依赖从 HyperCeiler 的 GitHub Packages 读取，CI 需要 `GPR_USER` / `GPR_TOKEN` 两个 secret（classic PAT，`read:packages`）。

## 已知限制

- 双击音量上键在灭屏触发时会同时留下两次正常音量步进（与系统「双击音量下极速相机」行为一致）。
- 背部轻敲传感器由系统在亮屏时注册，灭屏不响应。
- 国际版未适配（国际版「双击电源键」页会直接关闭）。
- 部分 Hook 依赖 securitycore 的内部实现（混淆名随系统升级可能变化），代码带运行时守卫，失效时降级不崩。
- 模块 App 只做状态展示与开关，具体手势动作仍在系统设置里配置。

## 项目结构

```
app/                     模块 App（Java/XML，UI 与偏好页）
library/common/          共享工具：PrefsBridge、Shell、日志、控件
library/core/            偏好页基础设施（SubSettings/Dashboard/Preference）
library/libhook/         Hook 实现（Kotlin）+ META-INF/xposed 三件套
```

- API：libxposed 102（`minApiVersion=102`、`targetApiVersion=102`、`staticScope=true`、`exceptionMode=protective`、`autoHotReload=false`）
- Java 入口：`com.mcxiaochen.hyperdusk.HyperDuskModule`
- applicationId：`com.mcxiaochen.hyperdusk`；compileSdk / minSdk / targetSdk = 37

## 许可证

AGPL-3.0。完整版权与派生说明见 [LICENSE](LICENSE)、[NOTICE](NOTICE)。
