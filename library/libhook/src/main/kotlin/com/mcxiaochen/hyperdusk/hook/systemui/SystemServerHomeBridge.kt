package com.mcxiaochen.hyperdusk.hook.systemui

import android.graphics.Rect
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HomeBridgeContract
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import io.github.libxposed.api.XposedModule

/**
 * `SystemUI` 侧实时桌面桥接客户端，通过 `IWindowManager` 现有 Binder 代理与 `system_server` 内的
 * `HomeBridgeService` 进行同步通信（0.1ms~5ms 级延迟）。
 */
internal class SystemServerHomeBridge(
    private val module: XposedModule,
) {

    data class LiveNode(
        val nodeId: Long,
        val kind: Int,
        val label: String,
        val bounds: Rect,
        val parentLabel: String,
    )

    data class LiveScene(
        val mode: Int,
        val pageIndex: Int,
        val totalPages: Int,
        val openFolderTitle: String,
        val nodes: List<LiveNode>,
        val bridgeAvailable: Boolean = true,
    ) {
        companion object {
            val UNAVAILABLE = LiveScene(
                mode = HomeBridgeContract.SCENE_NOT_READY,
                pageIndex = 0,
                totalPages = 0,
                openFolderTitle = "",
                nodes = emptyList(),
                bridgeAvailable = false,
            )

            val NOT_READY = LiveScene(
                mode = HomeBridgeContract.SCENE_NOT_READY,
                pageIndex = 0,
                totalPages = 0,
                openFolderTitle = "",
                nodes = emptyList(),
                bridgeAvailable = true,
            )
        }
    }

    data class PingResult(
        val alive: Boolean,
        val version: Int,
        val accessibilityReady: Boolean,
    )

    /** 进程级存活令牌，传给 `system_server` 绑定 `DeathRecipient`，进程异常退出时自动恢复桌面图层。 */
    private val deathToken: IBinder = Binder()

    @Volatile
    private var cachedWmsBinder: IBinder? = null

    fun ping(): PingResult {
        val binder = resolveWmsBinder() ?: return PingResult(false, 0, false)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(HomeBridgeContract.DESCRIPTOR)
            data.writeInt(HomeBridgeContract.OP_PING)
            val ok = binder.transact(HomeBridgeContract.TRANSACTION_BRIDGE, data, reply, 0)
            if (!ok) return PingResult(false, 0, false)
            reply.readException()
            val ver = reply.readInt()
            val a11yReady = reply.readInt() == 1
            PingResult(alive = ver > 0, version = ver, accessibilityReady = a11yReady)
        } catch (_: Throwable) {
            PingResult(false, 0, false)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun queryLiveScene(): LiveScene {
        val binder = resolveWmsBinder() ?: return LiveScene.UNAVAILABLE
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(HomeBridgeContract.DESCRIPTOR)
            data.writeInt(HomeBridgeContract.OP_QUERY_HOME_SCENE)
            val ok = binder.transact(HomeBridgeContract.TRANSACTION_BRIDGE, data, reply, 0)
            if (!ok) return LiveScene.UNAVAILABLE
            reply.readException()
            val mode = reply.readInt()
            val pageIndex = reply.readInt()
            val totalPages = reply.readInt()
            val openFolderTitle = reply.readString().orEmpty()
            val count = reply.readInt().coerceIn(0, 512)
            val nodes = ArrayList<LiveNode>(count)
            for (i in 0 until count) {
                val nodeId = reply.readLong()
                val kind = reply.readInt()
                val label = reply.readString().orEmpty()
                val left = reply.readInt()
                val top = reply.readInt()
                val right = reply.readInt()
                val bottom = reply.readInt()
                val parentLabel = reply.readString().orEmpty()
                nodes.add(
                    LiveNode(
                        nodeId = nodeId,
                        kind = kind,
                        label = label,
                        bounds = Rect(left, top, right, bottom),
                        parentLabel = parentLabel,
                    ),
                )
            }
            LiveScene(
                mode = mode,
                pageIndex = pageIndex,
                totalPages = totalPages,
                openFolderTitle = openFolderTitle,
                nodes = nodes,
                bridgeAvailable = true,
            )
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: queryLiveScene IPC failed", t)
            LiveScene.UNAVAILABLE
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun setLauncherAlpha(alpha: Float): Boolean {
        val binder = resolveWmsBinder() ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(HomeBridgeContract.DESCRIPTOR)
            data.writeInt(HomeBridgeContract.OP_SET_HOME_ALPHA)
            data.writeFloat(alpha.coerceIn(0f, 1f))
            data.writeStrongBinder(deathToken)
            val ok = binder.transact(HomeBridgeContract.TRANSACTION_BRIDGE, data, reply, 0)
            if (!ok) return false
            reply.readException()
            reply.readInt() == 1
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: setLauncherAlpha($alpha) IPC failed", t)
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun performNodeClick(nodeId: Long): Boolean {
        if (nodeId == -1L) return false
        val binder = resolveWmsBinder() ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(HomeBridgeContract.DESCRIPTOR)
            data.writeInt(HomeBridgeContract.OP_PERFORM_NODE_CLICK)
            data.writeLong(nodeId)
            val ok = binder.transact(HomeBridgeContract.TRANSACTION_BRIDGE, data, reply, 0)
            if (!ok) return false
            reply.readException()
            reply.readInt() == 1
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: performNodeClick($nodeId) IPC failed", t)
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun resolveWmsBinder(): IBinder? {
        cachedWmsBinder?.let { if (it.isBinderAlive) return it }
        val resolved = try {
            val smCls = ClassLoader.getSystemClassLoader().findClassOrNull("android.os.ServiceManager")
            val getService = smCls?.findMethodOrNull("getService", arrayOf(String::class.java))
            getService?.invoke(null, "window") as? IBinder
        } catch (_: Throwable) {
            null
        } ?: try {
            val wmgCls = ClassLoader.getSystemClassLoader().findClassOrNull("android.view.WindowManagerGlobal")
            val iwm = wmgCls?.findMethodOrNull("getWindowManagerService")?.invoke(null)
            iwm?.javaClass?.findMethodOrNull("asBinder")?.invoke(iwm) as? IBinder
        } catch (_: Throwable) {
            null
        }
        if (resolved != null) cachedWmsBinder = resolved
        return resolved
    }

    private companion object {
        const val TAG = HyperDuskKeys.TAG
    }
}
