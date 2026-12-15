package com.mcxiaochen.hyperdusk.config;

/**
 * `system_server` 与 `com.android.systemui` 之间的图标下沉实时桥接协议契约。
 *
 * 复用 `IWindowManager` 现有 Binder 通道的私有事务码，所有字段均为基础类型或标准 Parcel 结构，
 * 不依赖任何隐藏 API 编译桩。
 */
public final class HomeBridgeContract {

    private HomeBridgeContract() {
    }

    /** 自定义 Binder 事务码（ASCII 'HDSK'），落在系统自定义安全区间之外。 */
    public static final int TRANSACTION_BRIDGE = 0x4844534B;

    /** 接口校验令牌，与 `callingUid` 白名单共同防止第三方进程误触。 */
    public static final String DESCRIPTOR = "com.mcxiaochen.hyperdusk.IHomeBridge";

    /** 健康探针：检测 `system_server` 新桥接是否已在开机后激活。 */
    public static final int OP_PING = 1;

    /** 查询 `com.miui.home` 当前实时语义场景（页码 / 文件夹展开态 / 1px 原位坐标）。 */
    public static final int OP_QUERY_HOME_SCENE = 2;

    /** 控制 `com.miui.home` 桌面主窗口 `SurfaceControl` 透明度（0f 隐身 / 1f 恢复）。 */
    public static final int OP_SET_HOME_ALPHA = 3;

    /** 对 `com.miui.home` 指定语义节点派发原生 `ACTION_CLICK`（展开小文件夹 / 大文件夹）。 */
    public static final int OP_PERFORM_NODE_CLICK = 4;

    // ---- 实时场景模式 ----

    /** 当前不在可触发桌面态（负一屏、编辑态、抽屉、小组件页或无可用语义连接）。 */
    public static final int SCENE_NOT_READY = 0;

    /** 普通桌面主屏态（包含页码、当前屏图标/大小文件夹及 Dock 精确坐标）。 */
    public static final int SCENE_WORKSPACE = 1;

    /** 原生文件夹展开态（`com.miui.home:id/folder_grid_view` 可见，包含文件夹内图标坐标）。 */
    public static final int SCENE_OPEN_FOLDER = 2;

    // ---- 实时语义节点类型 ----

    public static final int NODE_APP = 1;
    public static final int NODE_SMALL_FOLDER = 2;
    public static final int NODE_BIG_FOLDER = 3;
    public static final int NODE_BIG_FOLDER_CHILD = 4;
    public static final int NODE_DOCK_APP = 5;
    public static final int NODE_DOCK_FOLDER = 6;
    public static final int NODE_OPEN_FOLDER_APP = 7;

    /** 协议版本号，便于 `SystemUI` 诊断日志确认 `system_server` 已升级。 */
    public static final int BRIDGE_VERSION = 1;
}
