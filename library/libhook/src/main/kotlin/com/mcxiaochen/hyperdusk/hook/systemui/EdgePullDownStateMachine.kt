package com.mcxiaochen.hyperdusk.hook.systemui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import kotlin.math.abs

/**
 * 屏幕左右中下部边缘贴边上滑手势状态机（`IDLE -> TRACKING -> ACTIVE -> COMMIT/CANCEL`），
 * 同时旁路识别主屏横向翻页手势以消除 `SemanticsPauseManager` 切屏瞬间旧页残留，
 * 并通过 [VelocityTracker] 输出实时与释放瞬间的真实手指速度供物理弹簧继承。
 */
internal class EdgePullDownStateMachine(
    private val canStart: () -> Boolean,
    private val listener: Listener,
) {

    enum class Side { LEFT, RIGHT }

    private enum class State { IDLE, SWIPE_TRACKING, EDGE_TRACKING, ACTIVE }

    interface Listener {
        fun onHomeHorizontalSwipe(deltaPage: Int, uptimeMs: Long)
        fun onActivated(side: Side, downTimeMs: Long, downX: Float, downY: Float, x: Float, y: Float)
        fun onMove(x: Float, y: Float, vx: Float, vy: Float)
        fun onCommit(x: Float, y: Float, vx: Float, vy: Float)
        fun onCancel(reason: String)
    }

    private var state: State = State.IDLE
    private var activeSide: Side = Side.RIGHT
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downTimeMs: Long = 0L
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var velocityTracker: VelocityTracker? = null

    fun onMotionEvent(event: MotionEvent, screenWidthPx: Int, screenHeightPx: Int, density: Float) {
        if (screenWidthPx <= 0 || screenHeightPx <= 0 || density <= 0f) return
        // 横屏不触发
        if (screenWidthPx >= screenHeightPx) {
            if (state == State.ACTIVE) {
                resetWithCancel("landscape")
            } else {
                resetSilent()
            }
            return
        }

        val action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN -> handleDown(event, screenWidthPx, screenHeightPx, density)
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (state == State.ACTIVE) {
                    resetWithCancel("multi_pointer")
                } else {
                    resetSilent()
                }
            }
            MotionEvent.ACTION_MOVE -> handleMove(event, density)
            MotionEvent.ACTION_UP -> handleUp(event, density)
            MotionEvent.ACTION_CANCEL -> {
                if (state == State.ACTIVE) {
                    resetWithCancel("action_cancel")
                } else {
                    resetSilent()
                }
            }
        }
    }

    private fun handleDown(event: MotionEvent, widthPx: Int, heightPx: Int, density: Float) {
        resetSilent()
        val x = event.rawX
        val y = event.rawY
        downTimeMs = event.downTime
        downX = x
        downY = y
        activePointerId = event.getPointerId(0)

        val edgeWidthPx = EDGE_WIDTH_DP * density
        val minY = heightPx * MIN_Y_RATIO
        val maxY = heightPx * MAX_Y_RATIO
        val side = when {
            y in minY..maxY && x <= edgeWidthPx -> Side.LEFT
            y in minY..maxY && x >= widthPx - edgeWidthPx -> Side.RIGHT
            else -> null
        }

        if (side != null && canStart()) {
            state = State.EDGE_TRACKING
            activeSide = side
            obtainVelocityTracker().addMovement(event)
        } else {
            // 非边缘起手同样采样轻量 VelocityTracker，以捕捉单手轻快 Fling 翻页（零额外 IPC）
            state = State.SWIPE_TRACKING
            obtainVelocityTracker().addMovement(event)
        }
    }

    private fun handleMove(event: MotionEvent, density: Float) {
        if (state == State.IDLE) return
        if (state == State.SWIPE_TRACKING) {
            velocityTracker?.addMovement(event)
            return
        }
        val idx = event.findPointerIndex(activePointerId)
        if (idx < 0) {
            if (state == State.ACTIVE) resetWithCancel("pointer_lost") else resetSilent()
            return
        }

        val vt = obtainVelocityTracker()
        vt.addMovement(event)

        val x = event.rawX
        val y = event.rawY
        if (state == State.ACTIVE) {
            vt.computeCurrentVelocity(1000, MAX_VELOCITY_PX)
            val vx = vt.getXVelocity(activePointerId)
            val vy = vt.getYVelocity(activePointerId)
            listener.onMove(x, y, vx, vy)
            return
        }

        val dx = x - downX
        val dy = y - downY
        val absDx = abs(dx)
        val upDy = -dy

        val abortSlopPx = HORIZONTAL_ABORT_DP * density
        val triggerSlopPx = TRIGGER_UP_DP * density

        // 横滑或向下滑立即放行，绝不抢占侧滑返回或翻页；保留 VelocityTracker 供抬手判定翻页方向与速度
        if (dy > abortSlopPx || (absDx >= abortSlopPx && absDx > upDy * HORIZONTAL_ABORT_RATIO)) {
            state = State.SWIPE_TRACKING
            return
        }

        if (upDy >= triggerSlopPx && upDy >= absDx * VERTICAL_DOMINANCE_RATIO) {
            state = State.ACTIVE
            listener.onActivated(activeSide, downTimeMs, downX, downY, x, y)
        }
    }

    private fun handleUp(event: MotionEvent, density: Float) {
        when (state) {
            State.ACTIVE -> {
                val vt = velocityTracker
                var vx = 0f
                var vy = 0f
                if (vt != null) {
                    vt.addMovement(event)
                    vt.computeCurrentVelocity(1000, MAX_VELOCITY_PX)
                    vx = vt.getXVelocity(activePointerId)
                    vy = vt.getYVelocity(activePointerId)
                }
                val x = event.rawX
                val y = event.rawY
                resetSilent()
                listener.onCommit(x, y, vx, vy)
            }

            State.SWIPE_TRACKING -> {
                val vt = velocityTracker
                var vx = 0f
                if (vt != null) {
                    vt.addMovement(event)
                    vt.computeCurrentVelocity(1000, MAX_VELOCITY_PX)
                    vx = vt.getXVelocity(activePointerId)
                }
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                val absDx = abs(dx)
                val absDy = abs(dy)
                val minSwipePx = PAGE_SWIPE_MIN_DP * density
                val minFlingDxPx = PAGE_FLING_MIN_DP * density
                val isHorizontalDominant = absDx >= absDy * PAGE_SWIPE_RATIO
                val isPageSwipe = isHorizontalDominant && (
                    absDx >= minSwipePx ||
                        (absDx >= minFlingDxPx && abs(vx) >= PAGE_FLING_MIN_VELOCITY_PX)
                    )
                resetSilent()
                if (isPageSwipe && canStart()) {
                    // 手指向左划 (dx < 0) 翻往下一页 (+1)，向右划 (dx > 0) 翻往上一页 (-1)
                    val deltaPage = if (dx < 0f) 1 else -1
                    listener.onHomeHorizontalSwipe(deltaPage, SystemClock.uptimeMillis())
                }
            }

            else -> resetSilent()
        }
    }

    private fun obtainVelocityTracker(): VelocityTracker {
        velocityTracker?.let { return it }
        return VelocityTracker.obtain().also { velocityTracker = it }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.let {
            try {
                it.recycle()
            } catch (_: Throwable) {
                // ignore
            }
        }
        velocityTracker = null
    }

    private fun resetWithCancel(reason: String) {
        resetSilent()
        listener.onCancel(reason)
    }

    private fun resetSilent() {
        recycleVelocityTracker()
        state = State.IDLE
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private companion object {
        // 兼顾厚手机壳（34dp）与单手斜向内划防误触（56° 纵向主导 + 15dp 快速横划放行）
        const val EDGE_WIDTH_DP = 34f
        const val MIN_Y_RATIO = 0.30f
        const val MAX_Y_RATIO = 0.92f
        const val HORIZONTAL_ABORT_DP = 15f
        const val HORIZONTAL_ABORT_RATIO = 0.85f
        const val TRIGGER_UP_DP = 26f
        const val VERTICAL_DOMINANCE_RATIO = 1.48f

        const val PAGE_SWIPE_MIN_DP = 42f
        const val PAGE_FLING_MIN_DP = 22f
        const val PAGE_FLING_MIN_VELOCITY_PX = 450f
        const val PAGE_SWIPE_RATIO = 1.20f
        const val MAX_VELOCITY_PX = 14_000f
    }
}
