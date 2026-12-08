# HyperDusk 开发与视觉一致性规范

本文档为 HyperDusk 仓库的协作与编码约束，所有涉及 UI、资源 XML 与系统 Hook 的修改必须严格遵守以下规则。

## 1. 界面层级与信息架构规范

HyperDusk 的功能导航严格采用**三级树形结构**，禁止跨级扁平平铺或把二级具体功能直接暴露在主页：

1. **一级主页**（`app/src/main/res/xml/settings_header.xml` + `HomePageFragment` + `HomeHeaderAdapter`）：
   - 仅存放模块级分类入口（例如「系统设置」「主题商店/主题壁纸」「魔改向」），所有一级入口置于同一分组卡片内，禁止插入破坏整体卡片感的多余分组 `<header android:title="..." />`。
   - 每个一级入口必须指向一个继承自 `CategoryPageFragment` 的二级页面，并在 `HomeHeaderAdapter` 右侧展示 `已开启/总数 已开启` 或 `已开启/已关闭`。
   - 新增自定义标题入口 ID 时，必须在 `HeaderAdapter#setIconAndTitle` 保护原始标题不被目标包名应用名称覆盖。
2. **二级分类页**（`CategoryPageFragment` + `app/src/main/res/xml/prefs_<category>.xml`）：
   - 按子域使用 `<PreferenceCategory>` 分组，承载各个具体功能的入口 `<Preference>`，每个入口指向对应的三级 `BaseFeatureFragment`。
3. **三级功能详情页**（`BaseFeatureFragment` + `app/src/main/res/xml/prefs_feature_<name>.xml`）：
   - 聚焦单一功能模块的控制、状态展示、快捷操作与生效说明。

## 2. UI 视觉一致性硬性规则

提交任何 UI / 布局改动前，必须对照以下条款逐项自检：

- **首页控件等宽对齐**：
  - 首页顶部搜索框（`search_mode_stub` / `@android:id/inputArea`）左右视觉外边缘必须与下方 `RecyclerView` 菜单卡片（`CardItemDecoration`）**严格等宽对齐**。
  - 修改 `HomePageFragment#onExtraPaddingChanged` 时，必须同步扣减 `fan.miuix` 搜索占位控件自身的固有水平缩进（`ContainerToken.PADDING_BASE_DP` / 4dp 级别），不得让搜索栏比下方卡片更窄或更宽。
- **详情页分组顺序与标题统一**：
  - 首个分组固定为 `<PreferenceCategory android:title="功能开关" />`，其中**仅放置 1 个主控 `<SwitchPreference>`**（标题格式为 `启用「...」`）。
  - 主控开关之后紧接只读状态卡片 `<com.mcxiaochen.hyperdusk.prefs.LayoutPreference android:key="pref_status_card" android:layout="@layout/preference_feature_status_card" ... />`，禁止使用自定义卡片尺寸破坏对齐。
  - 若有多个细分子开关，统一置于状态卡片下方的独立分组（如 `<PreferenceCategory android:title="显示与联动" />`），并绑定 `android:dependency` 跟随主开关，禁止与主开关混在同一分组或使用「（默认关闭）」等不一致标题后缀。
  - 操作区块标题固定为 `<PreferenceCategory android:title="操作" />`。
  - 底部说明固定使用 `<com.mcxiaochen.hyperdusk.prefs.NotePreference android:key="pref_feature_notes" android:title="生效说明" ... />`。
- **弹窗与控件风格统一**：
  - 宿主侧或模块内弹出对话框，应优先复用 `fan.appcompat.app.AlertDialog` 或宿主原生 `miuix.appcompat.app.AlertDialog`，不得直接使用原生 AOSP 样式破坏 MIUIX 深浅色一致性（仅当宿主类加载器不可用时才降级到系统 `AlertDialog`）。
  - 状态卡片文字应简洁单行优先，避免长句换行导致卡片高度与相邻控件失衡。

## 3. 默认开关、隐私与 Hook 稳定性规范

- **魔改 / 实验性功能默认关闭**：所有新增面向第三方外设或系统深度魔改的开关（如 OPPO 耳机原生控制及其贴图/超级岛/弹窗子开关），XML `android:defaultValue` 与代码读默认值均必须严格为 `false`。
- **进程唤醒与时序**：Xposed Hook 不得仅挂载懒加载 `Service#onCreate`；对于常驻系统扩展进程（如 `com.xiaomi.bluetooth` 的 `MiuiApplication#onCreate`），应在进程启动即建立上下文、广播接收与连接状态恢复，并在设置页异步 `onServiceConnected` 后主动补齐列表校验。
- **诊断与隐私脱敏**：面向用户的调试/适配信息提取功能，导出报告与日志中的蓝牙 MAC 地址后三字节必须统一脱敏为 `XX:XX:XX:**:**:**`，不得采集与设备协议无关的敏感数据。

## 4. 构建与提交前校验约束

- 本项目依赖私有 Maven 仓库（`fan.miuix`），**本地不运行 `./gradlew` 构建**，APK 构建与官方校验统一交由 GitHub Actions（`.github/workflows/verify.yml`）完成。
- 每次推送前必须在本地完成静态审计与协议字节级自测，确保：
  1. `scope.list` 与 `.github/workflows/verify.yml` 校验清单一致；
  2. 所有新增 XML、Java/Kotlin 资源 ID 与 `HyperDuskKeys` 常量引用闭合、大括号/圆括号配平且无上游包名残留；
  3. 确认推送后持续跟踪 CI 运行结果直至通过。
