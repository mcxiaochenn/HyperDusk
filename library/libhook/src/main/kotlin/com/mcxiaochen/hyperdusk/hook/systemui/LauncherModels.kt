package com.mcxiaochen.hyperdusk.hook.systemui

/**
 * 桌面与文件夹条目不可变数据模型（供 [LauncherLayoutRepository] 与 [IconPullDownOverlayView] 共享）。
 */
internal data class LauncherAppItem(
    val id: Long,
    val title: String,
    val packageName: String,
    val intentUri: String,
    val cellX: Int,
    val cellY: Int,
    val container: Long,
) {
    val iconCacheKey: String
        get() = if (intentUri.isNotEmpty()) "$packageName|$intentUri" else packageName
}

internal sealed interface LauncherSlot {
    val id: Long
    val cellX: Int
    val cellY: Int
    val spanX: Int
    val spanY: Int

    data class AppSlot(
        val app: LauncherAppItem,
    ) : LauncherSlot {
        override val id: Long get() = app.id
        override val cellX: Int get() = app.cellX
        override val cellY: Int get() = app.cellY
        override val spanX: Int get() = 1
        override val spanY: Int get() = 1
    }

    data class SmallFolderSlot(
        override val id: Long,
        val title: String,
        override val cellX: Int,
        override val cellY: Int,
        val children: List<LauncherAppItem>,
    ) : LauncherSlot {
        override val spanX: Int get() = 1
        override val spanY: Int get() = 1
    }

    data class BigFolderSlot(
        override val id: Long,
        val title: String,
        override val cellX: Int,
        override val cellY: Int,
        override val spanX: Int,
        override val spanY: Int,
        val children: List<LauncherAppItem>,
    ) : LauncherSlot {

        /** 2×2 大文件夹采用 3×3（9 格）；2×1 宽大文件夹采用 4×1（4 格）。 */
        val innerCols: Int get() = if (spanX >= 2 && spanY >= 2) 3 else 4
        val innerRows: Int get() = if (spanX >= 2 && spanY >= 2) 3 else 1
        val capacity: Int get() = innerCols * innerRows

        val hasOverflowExpandCell: Boolean
            get() = children.size > capacity

        val directApps: List<LauncherAppItem>
            get() = if (hasOverflowExpandCell) {
                children.take(capacity - 1)
            } else {
                children.take(capacity)
            }
    }
}

internal data class LauncherScreenPage(
    val screenId: Long,
    val screenOrder: Int,
    val cols: Int,
    val rows: Int,
    val slots: List<LauncherSlot>,
)

internal data class LauncherSnapshot(
    val pages: List<LauncherScreenPage>,
    val dockApps: List<LauncherAppItem>,
    val loadedAtMs: Long,
) {
    companion object {
        val EMPTY = LauncherSnapshot(emptyList(), emptyList(), 0L)
    }
}
