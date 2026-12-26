package com.dsh.watchreader.ui

import com.dsh.watchreader.Ui
import android.os.Handler
import com.dsh.watchreader.ui.library.LibraryLayout
import kotlin.math.abs

/**
 * 书架触摸状态机：长按、拖动、标签条横滑、置顶/删除/打开。
 *
 * 只决定“发生了什么”，实际打开书籍、删除、切换页面由 Host 执行。输入用纯
 * Touch 值表示，便于 host JVM 用假 Host/Scheduler 测试。
 */
internal class LibraryTouchController(
    private val host: Host,
    private val scheduler: Scheduler,
) {
    enum class Action { DOWN, MOVE, UP, CANCEL, OTHER }

    data class Touch(val action: Action, val x: Float, val y: Float)

    interface Scheduler {
        fun postDelayed(task: Runnable, delayMs: Long)
        fun remove(task: Runnable)
    }

    interface Host {
        fun unit(): Float
        fun listTop(): Float
        fun listBottom(): Float
        fun rowHeight(): Float
        fun scroll(): Int
        fun setScroll(value: Int)
        fun maxScroll(): Int
        fun touchGain(): Float
        fun indexAt(y: Float): Int
        fun actionBounds(index: Int): LibraryLayout.ActionBounds?
        fun tabScroll(): Float
        fun setTabScroll(value: Float)
        fun tabIndexAt(x: Float, y: Float): Int
        fun tabLeft(): Float
        fun tabRight(): Float
        fun emptyButtonVisible(): Boolean
        fun emptyRectContains(x: Float, y: Float): Boolean
        fun onLongPress(index: Int)
        /** 按下行号；-1 表示抬起/滑动取消按压高亮。默认空实现兼容既有 Host。 */
        fun onPress(index: Int) {}
        /** 带按下坐标的版本：书架用它区分按在卡片还是芯片上。 */
        fun onPressAt(index: Int, x: Float, y: Float) {
            onPress(index)
        }
        fun onOpenBook(index: Int)
        fun onTogglePin(index: Int)
        fun onDelete(index: Int)
        fun onTab(index: Int)
        fun onPressCancelled()
        fun saveScrollAnchor()
        fun invalidate()
    }

    class HandlerScheduler(private val handler: Handler) : Scheduler {
        override fun postDelayed(task: Runnable, delayMs: Long) {
            handler.postDelayed(task, delayMs)
        }

        override fun remove(task: Runnable) {
            handler.removeCallbacks(task)
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var downIndex = -1
    private var dragged = false
    private var horizontal = false
    private var downInTabs = false
    private var longPress: Runnable? = null
    private var emptyButtonGesture = false

    fun intercept(touch: Touch): Boolean {
        when (touch.action) {
            Action.DOWN -> {
                emptyButtonGesture = host.emptyButtonVisible() && host.emptyRectContains(touch.x, touch.y)
                if (emptyButtonGesture) beginTouch(touch.x, touch.y)
            }
            Action.MOVE -> if (emptyButtonGesture) {
                val d = host.unit()
                if (abs(touch.y - downY) > 8 * d ||
                    isHorizontalDrag(touch.x - downX, touch.y - downY, d)
                ) {
                    emptyButtonGesture = false
                    dragged = true
                    return true
                }
            }
            Action.UP -> if (emptyButtonGesture) {
                emptyButtonGesture = false
                if (!host.emptyRectContains(touch.x, touch.y)) return true
            }
            Action.CANCEL, Action.OTHER -> emptyButtonGesture = false
        }
        return false
    }

    fun touch(touch: Touch): Boolean {
        when (touch.action) {
            Action.DOWN -> beginTouch(touch.x, touch.y)
            Action.MOVE -> moveTouch(touch.x, touch.y)
            Action.UP -> endTouch(touch.x, touch.y)
            Action.CANCEL -> cancelPress()
            Action.OTHER -> Unit
        }
        return true
    }

    /** 页面暂停/销毁时清掉长按和未完成的按压状态。 */
    fun cancelPress() {
        removeLongPress()
        downIndex = -1
        downInTabs = false
        dragged = true
        emptyButtonGesture = false
        host.onPress(-1)
        host.onPressCancelled()
    }

    private fun beginTouch(x: Float, y: Float) {
        removeLongPress()
        downX = x
        downY = y
        dragged = false
        horizontal = false
        downInTabs = y < host.listTop()
        downIndex = if (downInTabs) -1 else host.indexAt(y)
        host.onPressAt(if (downIndex >= 0) downIndex else -1, x, y)
        if (downIndex >= 0) {
            val press = Runnable {
                dragged = true
                host.onPress(-1)
                host.onLongPress(downIndex)
            }
            longPress = press
            scheduler.postDelayed(press, Ui.LIBRARY_LONG_PRESS_MS)
        }
    }

    private fun moveTouch(x: Float, y: Float) {
        val d = host.unit()
        val dx = x - downX
        val dy = y - downY
        if (downInTabs) {
            if (abs(dx) > 6 * d) {
                removeLongPress()
                dragged = true
                host.setTabScroll(host.tabScroll() - dx)
                downX = x
                host.invalidate()
            }
            return
        }
        if (!horizontal && isHorizontalDrag(dx, dy, d)) {
            horizontal = true
            removeLongPress()
            host.onPress(-1)
        }
        if (horizontal) return
        if (abs(dy) > 8 * d) {
            if (!dragged) host.onPress(-1)
            dragged = true
            removeLongPress()
        }
        if (dragged) {
            host.setScroll(
                (host.scroll() - dy * host.touchGain())
                    .coerceIn(0f, host.maxScroll().toFloat())
                    .toInt(),
            )
            host.saveScrollAnchor()
            downY = y
            host.invalidate()
        }
    }

    private fun endTouch(x: Float, y: Float) {
        removeLongPress()
        host.onPress(-1)
        if (downInTabs) {
            if (dragged || x < host.tabLeft() || x > host.tabRight()) return
            val tab = host.tabIndexAt(x, y)
            if (tab >= 0) host.onTab(tab)
            return
        }
        if (horizontal || dragged) return
        val index = host.indexAt(y)
        if (index < 0) return
        // 分卷行没有置顶/删除按钮，整行点按直接打开。
        val bounds = host.actionBounds(index) ?: run {
            host.onOpenBook(index)
            return
        }
        when {
            inBounds(bounds.pinLeft, bounds.pinTop, bounds.pinRight, bounds.pinBottom, x, y) ->
                host.onTogglePin(index)
            inBounds(bounds.deleteLeft, bounds.deleteTop, bounds.deleteRight, bounds.deleteBottom, x, y) ->
                host.onDelete(index)
            else -> host.onOpenBook(index)
        }
    }

    private fun removeLongPress() {
        longPress?.let(scheduler::remove)
        longPress = null
    }

    private fun isHorizontalDrag(dx: Float, dy: Float, d: Float): Boolean =
        abs(dx) > 24 * d && abs(dx) > abs(dy) * 1.4f

    private fun inBounds(left: Float, top: Float, right: Float, bottom: Float, x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom
}
