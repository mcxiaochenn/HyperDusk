# HyperDusk「图标下沉手势」分阶段研发 TODO（已收尾）

> **目标体验**：复刻 ColorOS 14 单手「图标下沉手势」并融入 HyperOS 4 流光美学——在桌面或已展开文件夹内，单指从屏幕左/右中下部边缘贴边向上滑动，当前页图标与大小文件夹从桌面真实原位 120fps 物理弹簧飞落聚拢至拇指舒适区（底层实时壁纸完整保留，无浮窗卡片）；手指不离屏滑动选点，松手即启动目标应用或触发原生文件夹展开。
>
> **关键技术背景**：经对 `系统桌面_RELEASE-8.01.03.343-261102-12071722-R`（`com.miui.home`，`versionCode=801030343`）逆向探点确认，HyperOS 4 桌面为小米全新 **Rust + Flutter 3.38.3 AOT 重写的 `HyperLauncher`**（`android:hasCode="false"`，零 DEX，无 Java View 树）。最终架构采用「`system_server` 官方 `AMS.InteractionBridge` 实时语义桥接 + `SurfaceControl` 原位交叉淡隐 + `SystemUI` 120fps RK4 物理弹簧舞台与原生硬件流光模糊」，兼顾跨版本稳定性与免重启热更能力。

---

## 产品交互与范围约定

- **主屏图标**：
  - 普通 App 图标：HyperOS 4 `IconCustomizer` 主题图标与超椭圆遮罩，悬停 1.32× 放大高亮 + 顶部实时磨砂应用名胶囊 + 轻触震动反馈，**松手直接启动 App**。
  - **小文件夹（1×1）**：硬件实时高斯模糊流光玻璃 + 3×3 最多 9 格真实主题微缩预览，**松手恢复桌面并触发原生 HyperOS 文件夹展开**。
  - **大文件夹（`2x2` 3×3 / `2x1` 3×1）**：
    - 选中具体 App 图标 → **松手直接启动该 App**；
    - 子应用数超限时，末格渲染 2×2 真实后续子应用微缩预览，**松手正常触发原生文件夹展开**。
- **文件夹内部交互**：
  - 展开原生文件夹（`folder_grid_view`）后，在屏幕左/右边缘向上滑动**自动识别 `SCENE_OPEN_FOLDER`**，将当前文件夹内的 App 从原生位置聚拢至手指边单手点选。
- **Dock 栏（Hotseat）**：
  - 默认不参与下沉，支持在三级功能详情页通过独立子开关按需开启。
- **默认开关与安全守卫**：
  - 遵循 `AGENTS.md` 规范，功能主开关默认关闭（`false`）。
  - 负一屏、编辑模式、全局搜索、应用抽屉、横屏、多指触控与过渡动画态下自动禁入。

---

## Phase 0 & 0.5：桌面逆向与真机运行时门禁探点（已完成）

- [x] 提取并分析 `MiuiHome.apk`（`RELEASE-8.01.03.343`），确认 `HyperLauncher` 为 `hasCode=false` + `hyperos.rustruntime.v5` + Flutter 3.38.3 AOT + Rust FRB 架构。
- [x] 核对 `LauncherProvider`（`content://com.miui.home.launcher.settings`）及 `launcher4x7.db` 真机表结构（含文件夹子项按 `cellX` 线性排序、`cellY` 为历史残留的真实规律）。
- [x] 实证 `GestureStubLeft` / `GestureStubRight` 边缘拦截窗机制，确认边缘手势监听需落地在 `com.android.systemui` 侧。

---

## Phase 1：工程底座、NDK 构建链与三级 UI（已完成）

- [x] 扩展 `scope.list`、`HyperDuskKeys`、`HyperDuskModule` 与 `.github/workflows/verify.yml` 校验清单，新增 `com.miui.home` 作用域。
- [x] 在 `library/libhook` 接入 CMake + Android NDK（`arm64-v8a` / `c++20`）产出探针库 `libhyperdusk_home_probe.so` 与 CI 白名单审计。
- [x] 严格按 `AGENTS.md` 规范落地三级设置页：`settings_header.xml`（「系统桌面」）→ `HomeCategoryPageFragment` → `IconPullDownFeatureFragment`（默认关闭 + 只读状态卡 + `android:dependency` 子开关 + 重启作用域 + 生效说明）。

---

## Phase 2：实时桌面场景桥接与窗口隐身（已完成 · 升级为官方语义桥接方案）

- [x] 落地 `HomeRuntimeState`、`HomeStateStore`、`HomeStateTracker` 与 Native 探针 ABI v2 基础架构。
- [x] 升级为更稳定的 `system_server` 官方 `AccessibilityManagerService.InteractionBridge` + `AccessibilityInteractionClient`（开启节点缓存 ~4ms 预取整树），通过 `HomeBridgeContract` / `HomeBridgeService` 实时同步当前页码、原生文件夹展开态与 1px 屏幕坐标，支持 `ACTION_CLICK` 原生展开文件夹，跨版本免偏移失效。
- [x] 落地 `WindowState.mSurfaceControl` 透明度连续控制与三重安全兜底（`IBinder.DeathRecipient` + 12s 看门狗 + 窗口失焦自动恢复）。

---

## Phase 3：`SystemUI` 边缘手势拦截与厚壳人机工学（已完成）

- [x] 基于 `InputMonitorCompat` 实现双通道监听（主通道 `hyperdusk-icon-pulldown-pip-resize` 自动获得 `DO_NOT_PILFER` 抗 HyperOS `GestureStub` 极边缘穿透 + 辅助 `pilfer` 通道）。
- [x] 落地双屏 `displayId == 0` 焦点守卫、锁屏守卫与动态开关守卫（`SystemUiHomeGuard`）。
- [x] 放宽厚手机壳边缘阈值（边距 `36dp`、高度 `30%–92%`、上滑阈值 `22dp`、角度比 `1.25`、多指取消）并通过真机 4/4 自动化验收。

---

## Phase 4 + ColorOS 14 架构重构与两轮精修（已完成）

- [x] **无卡片原位聚拢舞台（`IconPullDownStageView`）**：废除旧版悬浮卡片与手动翻页条，保留底层实时壁纸，图标从真实桌面原位按 120fps RK4 物理弹簧飞落聚拢。
- [x] **切屏防旧页残留与动态网格学习**：记录桌面横向滑屏方向与时间窗（`650ms`），规避 `SemanticsPauseManager` 延迟导致的旧页残留。
- [x] **向下回退死区与可打断 1:1 跟手回退**：侧边回退带严格移出最靠边图标列并设 `36dp` 向下死区；聚拢阵内/悬停时永不误触发；底部保留 `18dp` 安全缓冲 + `14dp` 启动死区；支持任意时刻打断重聚与按手指释放速度弹簧归位。
- [x] **长按思考不误还原**：4 秒轻量心跳续期看门狗，按住思考任意时长不会 12 秒误还原。
- [x] **零单字占位 + HyperOS 4 主题图标与硬件实时模糊**：512 槽位单键缓存 + `IconCustomizer` 主题遮罩 + `HyperOsBlurPool`（`ViewRootImpl#createBackgroundBlurDrawable` SurfaceFlinger 硬件多区域实时高斯模糊）+ 文件夹子项 `cellX` 精确排序。

---

## Phase 5：收尾打磨、三通道分发升级与发布准备（已完成）

- [x] 修复 `AppInfoFragment` 活跃子功能统计未按 `HyperDuskKeys.defaultFeatureEnabled` 判定默认值的问题，并同步修正 `prefs_settings.xml` 总开关文案。
- [x] 升级全链路发布体系为 **稳定版（Release）/ 预览版（Beta Pre-Release）/ 开发版（CI）** 三通道，完善 App 侧切换、大陆 EdgeOne 分发（`/files/release` / `/files/beta` / `/files/ci`）与官网三通道下载中心。
- [x] 更新模块标语为 `Make HyperOS Great Again x2!`，并预写首个公开测试预览版双语发布说明 `docs/releases/v0.2.0-beta.1.md`。
- [x] 完成本地静态审计、前端构建校验与 GitHub Actions `Verify` CI 全绿验收。
