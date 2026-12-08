# HyperDusk

[![Verify](https://github.com/mcxiaochenn/HyperDusk/actions/workflows/verify.yml/badge.svg)](https://github.com/mcxiaochenn/HyperDusk/actions/workflows/verify.yml)
[![Release](https://img.shields.io/github/v/release/mcxiaochenn/HyperDusk)](https://github.com/mcxiaochenn/HyperDusk/releases)
[![License](https://img.shields.io/badge/license-AGPL--3.0-blue.svg)](LICENSE)

面向 **HyperOS 4.0 / Android 17（API 37）** 的纯原生 `libxposed` 模块：在系统设置「辅助功能 → 快捷手势」扩展原生缺失的手势能力、放行主题商店本地 `.mtz` 导入，并提供原生 MIUIX 界面与应用内双通道更新。

模块 UI 与偏好设置基础设施源自 [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)（AGPL-3.0，详见 [NOTICE](NOTICE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)），本仓库仅保留下面三项核心增强能力与模块运维基础能力，上游其余功能均已裁除。

## 功能

### 背部轻敲 → 手电筒
- **位置**：设置 → 辅助功能 → 快捷手势 → 背部轻敲。
- 为「轻敲两下 / 轻敲三下」补全被隐藏的「手电筒」选项；实际动作仍由系统执行（`miui.intent.action.TOGGLE_TORCH`），模块不直接控制硬件。
- 拦截系统在开机或切换用户时将背部轻敲 `turn_on_torch` 重置为 `none` 的逻辑。

### 快捷手势 → 双击音量上键
- **位置**：设置 → 辅助功能 → 快捷手势 →「双击音量上键」（模块注入入口）。
- 二级菜单复用系统「双击电源键」配置页，选项与原生保持一致。
- 仅在灭屏（含 AOD）状态触发并先点亮屏幕；亮屏、通话及媒体播放场景不触发。
- 配置键值保存在 `Settings.System` 的 `hyperdusk_double_click_volume_up`。

### 主题商店 → 允许本地 `.mtz` 导入
- **位置**：主题商店 → 我的 → 主题 →「从SD卡导入」。
- 恢复 `.mtz` 的本地解包入库流程，仅对**无在线商品 ID 的纯本地导入主题**放行应用前校验（修复空 `productId` 请求 `downloadRights` 导致的 `downloadRight|402`）。
- 不破解、不干预在线主题商店的付费或官方在线资源。

### 魔改向 → 为设备原生适配 OPPO（欢律系）耳机控制（默认关闭）
- **位置**：模块功能页 → 魔改向 →「为设备原生适配 OPPO 耳机控制」（整套开关默认关闭，按需开启）。
- 无需安装欢律 App（`com.heytap.headset`），在 `com.xiaomi.bluetooth` 单进程托管欢律 RFCOMM 协议栈，原生桥接至小米蓝牙耳机 MIUIX 详情页与融合设备中心音频卡片（三电量、降噪/通透及多档深度、双设备连接、大师调音 EQ、游戏低延迟、佩戴检测、触控手势与查找耳机）。
- 内置欢律白名单 85+ 款 OPPO / 一加耳机特征与官方透明高清贴图按需缓存（含离线高清矢量兜底图），支持接入超级岛 / 焦点通知与快连弹窗，并附带「一键提取耳机适配信息与日志」（MAC 后三字节自动脱敏）辅助新机型适配。

### 应用内更新与双通道分发
- **双通道 & 双渠道**（设置 → 更新）：
  - **更新通道**：支持 **稳定版**（GitHub Releases / `pages/files/release/`）与 **开发版**（CI 自动构建 / `pages/files/ci/`）；默认与当前安装包的构建通道保持一致。
  - **更新渠道**：支持 **中国大陆**（`https://hyperdusk.mcxiaochen.top`）与 **全球**（GitHub Releases / `pages` 分支直连）；首次启动通过正则识别系统属性与语言中的 `CN` 标识自动选择，用户手动更改后保留用户选项。
- **同签名无缝切换**：CI 开发版与正式 Release 均使用同一套 Release 密钥签名，可在不卸载应用的前提下在稳定版与开发版间自由覆盖切换。
- **校验与双模安装**：下载后校验 `SHA-256`；具备 Root 权限时优先通过 `su` 流式执行 `pm install` 静默安装，无 Root 或失败时自动降级拉起系统安装器。

## 下载与安装

前提：HyperOS 4.0 / Android 17（API 37）设备 + 支持 `libxposed API 102` 的框架（如 LSPosed 2.x / Vector 2.2 等，需支持 `system_server` 注入）。

1. 从 [GitHub Releases](https://github.com/mcxiaochenn/HyperDusk/releases) 或项目官网 [hyperdusk.mcxiaochen.top](https://hyperdusk.mcxiaochen.top) 下载 `HyperDusk-<version>-release.apk` 安装（稳定版与 CI 开发版共享正式签名，可直接覆盖升级）。
2. 在 Xposed 管理器中启用 HyperDusk，按模块声明勾选作用域：`system`、`com.android.settings`、`com.android.systemui`、`com.miui.securitycore`、`com.android.thememanager`（如需启用魔改向 OPPO 耳机原生控制，还需勾选 `com.xiaomi.bluetooth` 与 `com.milink.service`）。
3. 重启设备（或在模块「设置 / 主页右上角菜单」使用 Root 重启对应作用域），使 `system_server` 与宿主要求重新注入。
4. 在模块主页控制各子功能开关，并前往系统设置对应入口配置具体手势动作。

## 构建与部署

构建与发布均由 GitHub Actions（[.github/workflows/verify.yml](.github/workflows/verify.yml)）完成，本地不执行 Gradle 编译：

1. **Android 构建与审计**：JDK 25 + Gradle 9.7.1 + AGP 9.5.1 构建 `debug` 与 `release` 双 APK，`versionCode` 基于 `git rev-list --count HEAD` 递增；校验签名证书 SHA-256 指纹与 `xposed` 三件套、`scope.list` 七行作用域、无 Flutter/native 及上游包名残留。
2. **Release 发布**：推送 `v*` 标签后自动创建 GitHub Release 并附带签名 APK 与 `SHA256SUMS`。
3. **官网与 `/files/` 分发（`pages` 分支）**：自动构建 `website/` 静态前端，并将稳定版 / 开发版 APK 与版本索引 `files/updates.json` 推送至 `pages` 分支供 EdgeOne CDN 分发。

`fan.miuix` 依赖从 GitHub Packages 解析，CI 需配置 `GPR_USER` 与 `GPR_TOKEN`（`read:packages` 权限）。

## 已知限制

- 双击音量上键在灭屏触发时会伴随两次正常音量步进（与系统「双击音量下极速相机」行为一致）。
- 背部轻敲传感器由系统仅在亮屏状态监听，灭屏下不响应。
- 未针对 HyperOS 国际版完整适配（部分系统设置页入口在国际版上可能直接退出）。
- 部分 Hook 依赖 `securitycore` 内部实现，混淆名称随系统版本升级可能变化；模块内置运行时守卫，失效时自动降级避免宿主崩溃。

## 项目结构

```text
app/                     模块 Android 主工程（原生 MIUIX UI、设置、更新器与 Root 工具）
library/common/          跨模块共享工具：PrefsBridge、Shell、日志与控件
library/core/            偏好页基础设施（SubSettings / Dashboard / Preference）
library/provision/       向导与配置基础组件
library/libhook/         Hook 实现（Kotlin）与 META-INF/xposed 元数据
website/                 项目官网前端（Vite + React + TypeScript + Tailwind CSS）
```

- **API**：`libxposed 102`（`minApiVersion=102`、`targetApiVersion=102`、`staticScope=true`、`exceptionMode=protective`、`autoHotReload=false`）
- **Hook 入口**：`com.mcxiaochen.hyperdusk.HyperDuskModule`
- **applicationId**：`com.mcxiaochen.hyperdusk`（`compileSdk` / `minSdk` / `targetSdk = 37`）

## 许可证

基于 [AGPL-3.0](LICENSE) 协议开源，上游及第三方组件声明见 [NOTICE](NOTICE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
