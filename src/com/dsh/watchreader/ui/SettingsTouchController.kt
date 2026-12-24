package com.dsh.watchreader.ui

import kotlin.math.abs

/**
 * 设置页触摸状态机：子控件拖拽、页面滚动、卡片点击。
 *
 * 只做手势判定和滚动数值，实际控件滚动/写回由 Host 执行；输入用纯 Touch 值，
 * 可在 host JVM 用假 Host 测试。
 */
internal class SettingsTouchController(private val host: Host) {
    enum class Action { DOWN, MOVE, UP, CANCEL, OTHER }

    data class Touch(val action: Action, val x: Float, val y: Float)

    interface Host {
        fun touchSlop(): Float
        fun touchGain(): Float
        fun scroll(): Int
        fun setScroll(value: Int)
        fun maxScroll(): Int
        fun targetAt(x: Float, y: Float): Int?
        fun onScrollChanged()
        /** 整行卡片按压态：进入时给类型，拖动/抬起/取消时传 null。 */
        fun onPressedChanged(type: Int?)
        fun onCardTap(type: Int)
        fun invalidate()
    }

    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0
    private var downTarget: Int? = null
    private var dragged = false
    private var scrolling = false
    private var touching = false
    private var childDownX = 0f
    private var childDownY = 0f
    private var childDrag = false

    fun intercept(touch: Touch): Boolean {
        when (touch.action) {
            Action.DOWN -> {
                childDownX = touch.x
                childDownY = touch.y
                childDrag = false
                downScroll = host.scroll()
            }
            Action.MOVE -> {
                val dy = touch.y - childDownY
                if (abs(dy) > host.touchSlop() && abs(dy) >= abs(touch.x - childDownX)) {
                    if (!childDrag) host.onPressedChanged(null)
                    childDrag = true
                    moveScroll(downScroll - dy * host.touchGain())
                    return true
                }
            }
            Action.UP, Action.CANCEL, Action.OTHER -> Unit
        }
        return false
    }

    fun touch(touch: Touch): Boolean {
        if (childDrag) {
            if (touch.action == Action.MOVE) {
                moveScroll(downScroll - (touch.y - childDownY) * host.touchGain())
            } else {
                childDrag = false
            }
            return true
        }
        when (touch.action) {
            Action.DOWN -> {
                downX = touch.x
                downY = touch.y
                downScroll = host.scroll()
                downTarget = host.targetAt(touch.x, touch.y)
                dragged = false
                scrolling = false
                touching = true
                host.onPressedChanged(downTarget)
            }
            Action.MOVE -> {
                if (!touching) return true
                val dx = touch.x - downX
                val dy = touch.y - downY
                if (!dragged && (abs(dx) > host.touchSlop() || abs(dy) > host.touchSlop())) {
                    dragged = true
                    scrolling = abs(dy) >= abs(dx)
                    // 一开始拖滑就取消按键高亮，不能等手指抬起才恢复。
                    host.onPressedChanged(null)
                }
                if (scrolling) moveScroll(downScroll - dy * host.touchGain())
            }
            Action.UP -> {
                if (!touching) return true
                touching = false
                val target = downTarget
                downTarget = null
                host.onPressedChanged(null)
                val current = host.targetAt(touch.x, touch.y)
                if (!dragged &&
                    abs(touch.x - downX) <= host.touchSlop() &&
                    abs(touch.y - downY) <= host.touchSlop() &&
                    target != null && target == current
                ) {
                    host.onCardTap(target)
                }
            }
            Action.CANCEL, Action.OTHER -> {
                downTarget = null
                touching = false
                dragged = true
                host.onPressedChanged(null)
            }
        }
        return true
    }

    fun cancel() {
        downTarget = null
        touching = false
        dragged = true
        childDrag = false
        host.onPressedChanged(null)
    }

    private fun moveScroll(position: Float) {
        val next = position.coerceIn(0f, host.maxScroll().toFloat()).toInt()
        host.setScroll(next)
        host.onScrollChanged()
        host.invalidate()
    }
}
