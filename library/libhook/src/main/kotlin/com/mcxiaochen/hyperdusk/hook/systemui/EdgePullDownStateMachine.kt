package com.mcxiaochen.hyperdusk.hook.systemui

import android.view.MotionEvent
import kotlin.math.abs

/**
 * 屏幕左右中下部边缘贴边上滑手势状态机（`IDLE -> TRACKING -> ACTIVE -> COMMIT/CANCEL`）。
 *
 * 严格区分：
 *  - 贴边竖直上滑（`-dy >= 28dp` 且 `-dy >= 1.6 * |dx|`）→ 激活进入 `ACTIVE`；
 *  - 横向内滑（`|dx| >= 14dp` 且 `|dx| > |dy|`）或向下滑 → 立即退回 `IDLE`，不干预侧滑返回与翻页；
 *  - 多指触控（`ACTION_POINTER_DOWN`）→ 立即取消并退回 `IDLE`。
 */
internal class EdgePullDownStateMachine(
    private val canStart: () -> Boolean,
    private val listener: Listener,
) {

    enum class Side { LEFT, RIGHT }

    private enum class State { IDLE, TRACKING, ACTIVE }

    interface Listener {
        fun onActivated(side: Side, x: Float, y: Float)
        fun onMove(x: Float, y: Float)
        fun onCommit(x: Float, y: Float)
        fun onCancel(reason: String)
    }

    private var state: State = State.IDLE
    private var activeSide: Side = Side.RIGHT
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downX: Float = 0f
    private var downY: Float = 0f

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
            MotionEvent.ACTION_UP -> handleUp(event)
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
        val edgeWidthPx = EDGE_WIDTH_DP * density
        val minY = heightPx * MIN_Y_RATIO
        val maxY = heightPx * MAX_Y_RATIO
        if (y < minY || y > maxY) return

        val side = when {
            x <= edgeWidthPx -> Side.LEFT
            x >= widthPx - edgeWidthPx -> Side.RIGHT
            else -> return
        }

        if (!canStart()) return

        state = State.TRACKING
        activeSide = side
        activePointerId = event.getPointerId(0)
        downX = x
        downY = y
    }

    private fun handleMove(event: MotionEvent, density: Float) {
        if (state == State.IDLE) return
        val idx = event.findPointerIndex(activePointerId)
        if (idx < 0) {
            if (state == State.ACTIVE) resetWithCancel("pointer_lost") else resetSilent()
            return
        }

        val x = event.rawX
        val y = event.rawY
        if (state == State.ACTIVE) {
            listener.onMove(x, y)
            return
        }

        val dx = x - downX
        val dy = y - downY
        val absDx = abs(dx)
        val upDy = -dy

        val abortSlopPx = HORIZONTAL_ABORT_DP * density
        val triggerSlopPx = TRIGGER_UP_DP * density

        // 横滑或向下滑立即放行，绝不抢占侧滑返回或翻页
        if (dy > abortSlopPx || (absDx >= abortSlopPx && absDx > upDy)) {
            resetSilent()
            return
        }

        if (upDy >= triggerSlopPx && upDy >= absDx * VERTICAL_DOMINANCE_RATIO) {
            state = State.ACTIVE
            listener.onActivated(activeSide, x, y)
        }
    }

    private fun handleUp(event: MotionEvent) {
        if (state == State.ACTIVE) {
            val x = event.rawX
            val y = event.rawY
            resetSilent()
            listener.onCommit(x, y)
        } else {
            resetSilent()
        }
    }

    private fun resetWithCancel(reason: String) {
        resetSilent()
        listener.onCancel(reason)
    }

    private fun resetSilent() {
        state = State.IDLE
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private companion object {
        // 放宽至 36dp 与 1.25 角度比，适配厚手机壳与自然拇指弧线上滑
        const val EDGE_WIDTH_DP = 36f
        const val MIN_Y_RATIO = 0.30f
        const val MAX_Y_RATIO = 0.92f
        const val HORIZONTAL_ABORT_DP = 18f
        const val TRIGGER_UP_DP = 22f
        const val VERTICAL_DOMINANCE_RATIO = 1.25f
    }
}
