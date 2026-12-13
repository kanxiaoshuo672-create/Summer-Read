package com.dsh.watchreader.ui.reader

import android.os.Handler

/**
 * 合集续读的「下一本」提示：末章末尾的按钮文案、3 秒自动续读倒计时，以及
 * 末章末尾等下一卷查询结果的短暂等待。
 *
 * 这里只维护状态和定时器；绘制、打开下一本和「最后一章」提示都交给 [Host]。
 */
internal class ReaderNextPrompt(private val handler: Handler, private val host: Host) {
    interface Host {
        /** 当前是否已经知道下一卷。 */
        fun hasNext(): Boolean

        /** 下一卷查询是否已经结束（查到或确认没有）。 */
        fun isNextResolved(): Boolean

        /** 打开下一卷；auto 为 true 时保持自动滚屏。 */
        fun openNext(auto: Boolean)

        /** 按钮文案/倒计时变化后刷新绘制。 */
        fun refreshReader()

        /** 末章末尾没有下一卷。 */
        fun reportNoNext()
    }

    private var countdown = -1
    private var waiting = false
    private var continueAuto = false

    /** 倒计时剩余秒数；-1 表示没有在倒计时。 */
    val remaining: Int get() = countdown

    private val tick = object : Runnable {
        override fun run() {
            if (!host.hasNext()) return
            if (countdown <= 1) {
                countdown = -1
                host.openNext(continueAuto)
                return
            }
            countdown--
            host.refreshReader()
            handler.postDelayed(this, 1000)
        }
    }

    private val timeout = object : Runnable {
        override fun run() {
            if (!waiting) return
            waiting = false
            if (!host.hasNext()) host.reportNoNext()
        }
    }

    /**
     * 读到末章末尾：有下一卷就进入 3 秒倒计时，没有就提示最后一章。
     *
     * 自动滚屏和手动翻页都走这里——「合集内续读」就是读完一卷自动接下一卷，
     * 只在自动滚屏里生效等于大部分人都用不到。下一卷还在后台查时先等一小会儿，
     * 查到后由 [acceptNext] 接上倒计时。
     *
     * @param continueAuto 下一卷是否继续自动滚屏（自动滚屏读完时为 true，
     * 手动翻页读完时为 false，避免突然自己滚起来）。
     */
    fun prompt(continueAuto: Boolean) {
        cancel()
        this.continueAuto = continueAuto
        if (!host.hasNext()) {
            if (!host.isNextResolved()) {
                waiting = true
                handler.postDelayed(timeout, WAIT_MS)
            } else {
                host.reportNoNext()
            }
            return
        }
        countdown = COUNTDOWN_SECONDS
        handler.postDelayed(tick, 1000)
        host.refreshReader()
    }

    /** 下一卷状态更新后调用：刚在末尾等过的话，接着开始倒计时。 */
    fun acceptNext() {
        val wasWaiting = waiting
        cancel()
        if (wasWaiting && host.hasNext()) prompt(continueAuto)
    }

    /** 任意触摸、返回、换书或离开页面都取消。 */
    fun cancel() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(timeout)
        countdown = -1
        waiting = false
    }

    private companion object {
        const val COUNTDOWN_SECONDS = 3
        const val WAIT_MS = 2_500L
    }
}
