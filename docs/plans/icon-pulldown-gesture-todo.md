# HyperDusk「图标下沉手势」分阶段研发 TODO

> **目标体验**：复刻 ColorOS 单手「图标下沉手势」——在桌面或已展开文件夹内，单指从屏幕左/右中下部边缘贴边向上滑动，图标收敛至拇指舒适区；手指不离屏滑动选点，松手即打开目标应用或展开对应文件夹。
>
> **关键技术背景**：经对 `系统桌面_RELEASE-8.01.03.343-261102-12071722-R`（`com.miui.home`，`versionCode=801030343`）逆向探点确认，该版本为小米全新 **Rust + Flutter 3.38.3 AOT 重写的 `HyperLauncher`**（`android:hasCode="false"`，零 DEX，依赖 `hyperos.rustruntime.v5`、`libapp_launcher.so` 与 `libapp.so`）。详细逆向证据见本地 `.research/notes/miuihome-icon-pulldown.md`。

---

## 产品交互与 MVP 范围约定

- **主屏图标**：
  - 普通 App 图标：悬浮高亮 + 顶部应用名气泡 + 轻震动反馈，**松手直接启动 App**。
  - **小文件夹（1×1）**：展示文件夹聚合图标，**松手直接展开文件夹**。
  - **大文件夹（`1x2` / `2x1` / `2x2_4` / `2x2_9`）**：
    - 选中其中的具体 App 图标 → **松手直接打开该 App**；
    - 当大文件夹内 App 数量大于单屏直达格数（例如 `2x2_9` 大于 9 个，最后一格为「展开文件夹」控件）且选中该最后一格 → **松手正常展开文件夹**。
- **文件夹内部交互**：
  - 展开文件夹（`FolderSheet`）后，在屏幕左/右边缘向上滑动**同样支持图标下沉手势**，收敛当前文件夹内的 App 图标并支持单手松手直开。
- **Dock 栏（Hotseat）**：
  - 默认**不参与下沉**（本身已在底部单手可达区），后续预留独立子开关。
- **默认开关与安全守卫**：
  - 遵循 `AGENTS.md` 规范，功能主开关默认关闭（`false`）。
  - 编辑模式、负一屏、全局搜索、应用抽屉、横屏、多指触控、过渡动画态下自动禁入，不拦截原生手势。

---

## Phase 0：目标桌面 APK 逆向探点（已完成）

- [x] 提取并归档 `MiuiHome.apk`（`RELEASE-8.01.03.343-261102-12071722-R`）至 `.research/device/MiuiHome.apk`。
- [x] 解码 `AndroidManifest.xml` 与原生库结构，确认 `HyperLauncher` 为 `hasCode=false` + `hyperos.rustruntime.v5` + Flutter 3.38.3 AOT + Rust FRB 架构。
- [x] 确认桌面布局仍保留 `LauncherProvider`（`content://com.miui.home.launcher.settings`）及 SQLite `favorites` / `screens` 表。
- [x] 确认大小文件夹形态（`folder_1x2`、`folder_2x1`、`folder_2X2_4`、`folder_2X2_9`、`FolderSheet`）。
- [x] 核对 `MiuiSystemUI` 的 `EdgeBackGestureHandler`，证实 AOSP 侧滑返回已禁用，全面屏侧滑返回完全收归 `com.miui.home` 自身（`TouchInteractionService` / `BackGesture`）。
- [x] 输出完整逆向笔记 `.research/notes/miuihome-icon-pulldown.md`。

---

## Phase 0.5：真机运行时门禁探点（已完成 · 已拍板路线 B）

- [x] **核查 `hyperos.rustruntime.v5` 与进程实态**：实测 `/system_ext/framework/hyperos.rustruntime.jar` 仅为 898B 声明桩，`com.miui.home` 运行在纯原生 Rust 运行时（`libhyper_os_app_private.dylib.so` + `libhyper_os_flutter.so` + `libapp_launcher.so` + `libapp.so`），进程内无 Java `Activity` / `DecorView` / `ViewRootImpl`。
- [x] **核对 `favorites` / `screens` 真实表结构**：确认 `/data/user_de/0/com.miui.home/databases/launcher4x7.db` 与 `content://com.miui.home.launcher.settings` 均可用；实证 `itemType=0`（App）、`2`（1×1 小文件夹）、`22`（2×2 大文件夹）、`52`（2×1 大文件夹）、`4/19/1003`（小组件）。
- [x] **核对全面屏边缘手势窗口与输入链**：实证 `com.miui.home` 在主窗上方挂载了 `GestureStubLeft` / `GestureStubRight`（`ty=MAGNIFICATION_OVERLAY`，各宽 68px，`y∈[300,2562]`），故边缘手势拦截需放在 `system_server` / `com.android.systemui` 侧。
- [x] **技术路线最终拍板**：选定 **路线 B（混合架构：Java/Xposed 系统层拦截与原生 Overlay + C++/NDK Native Hook 实时状态同步）**，同时内置**安全降级兜底**（若桌面升级导致 Native 状态探针暂未命中，自动降级为浮层内手势切屏与原地展开文件夹，保证永不崩溃）。

---

## Phase 1：HyperDusk 工程底座、NDK 构建链与三级 UI 骨架（已完成）

- [x] **扩展作用域与模块分发**：
  - 更新 `library/libhook/src/main/resources/META-INF/xposed/scope.list`，新增 `com.miui.home`（配合已有 `system` 与 `com.android.systemui`）。
  - 同步更新 `HyperDuskKeys`（`PKG_HOME`、`MODULE_SCOPES`、`FEATURE_ICON_PULLDOWN` 及子配置 key，默认 `false`）、`HyperDuskModule.kt` 与 `.github/workflows/verify.yml` 作用域校验清单。
- [x] **引入 C++/NDK Native Hook 构建基础设施**：
  - 在 `library/libhook` 接入 CMake + Android NDK（`arm64-v8a`、`c++20`），产出零侵入探针库 `libhyperdusk_home_probe.so` 与 `HomeNativeBridge`。
  - 同步更新 `.github/workflows/verify.yml` 安装对应 NDK/CMake 工具链并白名单强校验 `lib/arm64-v8a/libhyperdusk_home_probe.so`（CI Run `#49505590186` 全绿）。
- [x] **搭建 HyperDusk 三级设置页面（严格遵循 `AGENTS.md` 视觉与分组规范）**：
  - 一级主页 `settings_header.xml` 新增「系统桌面」入口（并保护 `HeaderAdapter#setIconAndTitle` 自定义标题）。
  - 二级分类页 `prefs_miui_home.xml` + `HomeCategoryPageFragment`。
  - 三级功能详情页 `prefs_feature_icon_pulldown.xml` + `IconPullDownFeatureFragment`（默认关闭 + 只读状态卡 + `android:dependency` 子开关 + 重启系统桌面 + 生效说明）。

---

## Phase 2：桌面实时状态同步与 Native FRB 探针（核心落地）

- [x] **跨模块状态契约与存储**：新增不可变状态快照 `HomeRuntimeState` 与 `system_server` 无锁存储 `HomeStateStore`。
- [x] **`system_server` 零耦合状态跟踪器（Layer 1）**：通过 `HomeStateTracker` 旁路监听 `WallpaperController#setWindowWallpaperPosition` 与 `setWallpaperZoomOut`，跨版本零失效实时跟踪 `currentScreenIndex`、`screenCount` 与 `wallpaperZoom`。
- [x] **Native 探针升级 ABI v2（Layer 2）**：升级 `libhyperdusk_home_probe.so` 实现 `dlopen(RTLD_NOLOAD)` + `dlsym` 解析 `frb_get_rust_content_hash` / `frb_pde_ffi_dispatcher_primary` / `frb_pde_ffi_dispatcher_sync`，并具备版本不匹配自动降级逻辑。
- [ ] **真机采集 `frbContentHash` 与 `openFolderId` 精细绑定**（待真机跑通 Phase 2 CI 包后按实测日志决定是否需要追加 Inline Hook）。

---

## Phase 3：`SystemUI` 边缘手势拦截与防冲突（已完成 · 真机 4/4 通过）

- [x] 在 `com.android.systemui` 侧通过内置 `InputMonitorCompat` 建立双通道监听（主通道 `hyperdusk-icon-pulldown-pip-resize` 自动获得 `DO_NOT_PILFER` 抗 HyperOS `GestureStub` 极边缘穿透 + 辅助 `pilfer` 通道）。
- [x] 落地 `SystemUiHomeGuard`（适配双屏 `displayId=0` 主屏焦点守卫 + 锁屏守卫 + 动态开关守卫）。
- [x] 落地 `EdgePullDownStateMachine` 并放宽厚手机壳人机工学阈值（边距 `36dp`、高度 `30%–92%`、上滑阈值 `22dp`、角度比 `1.25`、多指自动取消）。
- [x] 真机 ADB 4 项自动化验收全绿（极右 `x=1205`、极左 `x=15`、横滑返回放行、屏幕中央放行）。

---

## Phase 4：镜像收敛浮层与大小文件夹/文件夹内全场景交互（核心落地）

- [x] **桌面数据加载与缓存（`LauncherLayoutRepository`）**：
  - `SystemUI` 同进程直接查询 `LauncherProvider`（`screens` + `favorites`）并注册 `ContentObserver` 自动刷新；
  - 后台单线程异步解码并 LRU 缓存应用图标 `Bitmap` 与标签，过滤小组件（`itemType=4/19/1003`）。
- [x] **全场景微缩条目建模与松手执行**：
  - 主屏普通 App（`itemType=0/1/14`）→ 松手直接启动；
  - 主屏小文件夹（`itemType=2`，1×1）→ 2×2 迷你预览方块，松手在浮层内原地展开文件夹全部 App；
  - 主屏大文件夹（`itemType=22` 2×2 / `itemType=52` 2×1）→ 直达子 App 格松手直开，超限末格渲染四点展开控件，松手原地展开文件夹全部 App；
  - 多页桌面页码胶囊条（悬停切屏 + 记忆页码）。
- [x] **120fps 单 Canvas 浮层与动效（`IconPullDownOverlayView` + `IconPullDownOverlayManager`）**：
  - 左侧靠左下聚合、右侧靠右下聚合、自适应深浅色、弹簧进退场、悬停 1.32× 放大高亮、防拇指遮挡应用名气泡、切图标轻触震动反馈。

---

## Phase 5：真机手感打磨、诊断与发布验收

- [ ] 接入 HyperDusk 诊断日志（脱敏记录触发次数、Native 探针命中/降级状态、手势拦截状态与异常回退原因）。
- [ ] 覆盖边界场景真机回归测试：
  - 桌面切换深浅色主题 / 更换图标包 / 切换网格密度 / 增删卸载应用 / 旋转屏幕 / 桌面进程重启；
  - 主屏小文件夹、大文件夹（≤9 与 >9）、原生文件夹展开态内下沉、全面屏手势 vs 三键导航。
- [ ] 本地静态审计（`scope.list` / `verify.yml` / 常量引用 / 布局对齐）+ GitHub Actions CI 全绿。
- [ ] 更新发布说明与功能演示文档。
