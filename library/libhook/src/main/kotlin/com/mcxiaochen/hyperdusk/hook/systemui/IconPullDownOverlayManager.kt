package com.mcxiaochen.hyperdusk.hook.systemui

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import io.github.libxposed.api.XposedModule

/**
 * `SystemUI` 侧收敛浮层窗口生命周期管理器（实现 [IconPullDownInputController.OverlaySink]）。
 *
 * 负责：
 *  - 在手势激活时挂载全屏透明 `TYPE_APPLICATION_OVERLAY` 窗口（拖动期 `FLAG_NOT_TOUCHABLE` 透传给 InputMonitor）；
 *  - 悬停切换条目时触发轻触震动；
 *  - 松手命中普通 App / 大文件夹子 App 时立即启动目标应用并收起浮层；
 *  - 松手命中小文件夹或大文件夹末位展开格时，原地展开文件夹并将窗口切为可点选模式，实现全程单手直开。
 */
internal class IconPullDownOverlayManager(
    private val module: XposedModule,
    private val context: Context,
    private val repository: LauncherLayoutRepository,
) : IconPullDownInputController.OverlaySink {

    private val windowManager: WindowManager? =
        context.getSystemService(WindowManager::class.java)
    private val vibrator: Vibrator? =
        context.getSystemService(Vibrator::class.java)

    private var overlayView: IconPullDownOverlayView? = null
    private var attached: Boolean = false
    private var lastPageIndex: Int = 0

    init {
        repository.setOnDataChangedListener {
            overlayView?.refreshData(repository.getSnapshot())
        }
    }

    override fun onActivated(side: EdgePullDownStateMachine.Side, x: Float, y: Float) {
        val snapshot = repository.getSnapshot()
        if (snapshot.pages.isEmpty()) {
            module.log(Log.WARN, TAG, "icon_pulldown: overlay skipped, launcher snapshot empty")
            return
        }
        val view = ensureView()
        attachWindow(view, touchable = false)
        view.showForGesture(
            triggerSide = side,
            data = snapshot,
            pageIndex = lastPageIndex,
            includeDockBar = readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_INCLUDE_DOCK, false),
            showBubble = readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_LABEL_BUBBLE, true),
        )
        view.updatePointer(x, y)
    }

    override fun onMove(x: Float, y: Float) {
        if (!attached) return
        overlayView?.updatePointer(x, y)
    }

    override fun onCommit(x: Float, y: Float) {
        if (!attached) return
        val view = overlayView ?: return
        val target = view.updatePointer(x, y) ?: view.currentHoveredTarget()
        when (target) {
            is IconPullDownOverlayView.HitTarget.AppTarget -> {
                launchAppSafe(target.app)
                dismissAnimated()
            }

            is IconPullDownOverlayView.HitTarget.ExpandFolderTarget -> {
                // 保持单手舒适区，原地展开文件夹并切为可点击模式
                updateWindowTouchable(touchable = true)
                view.enterExpandedFolder(target.title, target.children)
                performTickHaptic()
                module.log(Log.INFO, TAG, "icon_pulldown: expanded folder '${target.title}' (${target.children.size} apps)")
            }

            is IconPullDownOverlayView.HitTarget.PageTabTarget -> {
                lastPageIndex = target.pageIndex
                dismissAnimated()
            }

            null -> dismissAnimated()
        }
    }

    override fun onCancel(reason: String) {
        if (!attached) return
        dismissAnimated()
    }

    private fun ensureView(): IconPullDownOverlayView {
        overlayView?.let { return it }
        val view = IconPullDownOverlayView(
            context = context,
            repository = repository,
            callbacks = object : IconPullDownOverlayView.Callbacks {
                override fun onHoverTargetChanged(target: IconPullDownOverlayView.HitTarget?) {
                    if (target != null) performTickHaptic()
                }

                override fun onLaunchApp(app: LauncherAppItem) {
                    launchAppSafe(app)
                    dismissAnimated()
                }

                override fun onSwitchPage(pageIndex: Int) {
                    lastPageIndex = pageIndex
                }

                override fun onDismissRequested() {
                    dismissAnimated()
                }
            },
        )
        overlayView = view
        return view
    }

    private fun attachWindow(view: IconPullDownOverlayView, touchable: Boolean) {
        val wm = windowManager ?: return
        val params = buildLayoutParams(touchable)
        try {
            if (!attached) {
                wm.addView(view, params)
                attached = true
            } else {
                wm.updateViewLayout(view, params)
            }
        } catch (t: Throwable) {
            module.log(Log.ERROR, TAG, "icon_pulldown: attach overlay window failed", t)
            attached = false
        }
    }

    private fun updateWindowTouchable(touchable: Boolean) {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        if (!attached) return
        try {
            wm.updateViewLayout(view, buildLayoutParams(touchable))
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "icon_pulldown: update overlay touchable failed", t)
        }
    }

    private fun dismissAnimated() {
        val view = overlayView ?: return
        if (!attached) return
        view.animateDismiss { detachWindow() }
    }

    private fun detachWindow() {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        if (!attached) return
        try {
            wm.removeViewImmediate(view)
        } catch (_: Throwable) {
            // 忽略窗口已移除异常
        } finally {
            attached = false
        }
    }

    private fun buildLayoutParams(touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = WINDOW_TITLE
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun launchAppSafe(app: LauncherAppItem) {
        val launched = try {
            val intent = Intent.parseUri(app.intentUri, 0).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            try {
                val fallback = context.packageManager.getLaunchIntentForPackage(app.packageName)
                if (fallback != null) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(fallback)
                    true
                } else {
                    false
                }
            } catch (_: Throwable) {
                false
            }
        }
        module.log(
            Log.INFO,
            TAG,
            "icon_pulldown: launch app '${app.title}' (${app.packageName}) ok=$launched",
        )
    }

    private fun performTickHaptic() {
        if (!readBooleanPref(HyperDuskKeys.PREF_ICON_PULLDOWN_HAPTIC, true)) return
        try {
            vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } catch (_: Throwable) {
            // 忽略震动异常
        }
    }

    private fun readBooleanPref(key: String, defaultValue: Boolean): Boolean = try {
        HyperDuskPrefs.getBoolean(key, defaultValue)
    } catch (_: Throwable) {
        defaultValue
    }

    private companion object {
        const val TAG = HyperDuskKeys.TAG
        const val WINDOW_TITLE = "HyperDuskIconPullDownOverlay"
    }
}
