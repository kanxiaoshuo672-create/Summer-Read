package com.dsh.watchreader.ui.reader

import android.os.Handler
import android.os.SystemClock
import android.view.MotionEvent

/**
 * 阅读页「↶ 返回原位」胶囊的生命周期与命中处理。
 *
 * 只使用阅读页已有的 Handler 调度 3.5s 停留和 220ms 淡出；重复跳转先移除
 * 旧任务再重置时长，脱离页面时由调用方显式清理。
 */
internal class ReaderOriginHint(
    private val handler: Handler,
    private val invalidate: () -> Unit,
    private val inCapsule: (Float, Float) -> Boolean,
    private val onConfirm: () -> Unit,
) {
    private var visible = false
    private var fadeStart = -1L
    private var down = false

    private val fadeRunnable = Runnable {
        if (!visible) return@Runnable
        fadeStart = SystemClock.uptimeMillis()
        invalidate()
        handler.postDelayed(clearRunnable, FADE_MS)
    }
    private val clearRunnable = Runnable {
        visible = false
        fadeStart = -1L
        invalidate()
    }

    /**
     * 显示并开始停留倒计时。[validForMs] 是 origin 的剩余有效期；胶囊不会在
     * origin 失效后仍保持可点击。传 [Long.MAX_VALUE] 时只受常驻时长限制。
     */
    fun show(validForMs: Long = Long.MAX_VALUE) {
        val stay = minOf(STAY_MS, validForMs - FADE_MS)
        if (stay <= 0L) {
            hide()
            return
        }
        handler.removeCallbacks(fadeRunnable)
        handler.removeCallbacks(clearRunnable)
        visible = true
        fadeStart = -1L
        down = false
        handler.postDelayed(fadeRunnable, stay)
        invalidate()
    }

    fun hide() {
        handler.removeCallbacks(fadeRunnable)
        handler.removeCallbacks(clearRunnable)
        visible = false
        fadeStart = -1L
        down = false
        invalidate()
    }

    fun alpha(): Float {
        if (!visible) return 0f
        if (fadeStart < 0L) return 1f
        return (1f - (SystemClock.uptimeMillis() - fadeStart) / 220f).coerceIn(0f, 1f)
    }

    fun needsFrame(): Boolean = visible && fadeStart >= 0L

    /** 返回 true 表示本次事件已被撤销胶囊消费。 */
    fun onTouch(e: MotionEvent): Boolean {
        val action = e.actionMasked
        val hit = visible && alpha() > 0f && inCapsule(e.x, e.y)
        if (action == MotionEvent.ACTION_DOWN && hit) {
            down = true
            invalidate()
            return true
        }
        if (down) {
            if (action == MotionEvent.ACTION_UP && hit) {
                down = false
                hide()
                onConfirm()
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                down = false
            }
            invalidate()
            return true
        }
        return false
    }

    private companion object {
        const val STAY_MS = 3500L
        const val FADE_MS = 240L
    }
}
