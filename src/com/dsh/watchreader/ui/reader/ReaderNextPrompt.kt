package com.dsh.watchreader.ui.reader

import android.os.Handler

/** 阅读页倒计时使用的调度器；抽出来让续读状态机可以在 Host 单测里推进时间。 */
internal interface NextPromptScheduler {
    fun postDelayed(runnable: Runnable, delayMs: Long)
    fun removeCallbacks(runnable: Runnable)
}

/**
 * 合集续读的「下一本」提示：末章末尾的按钮文案、3 秒自动续读倒计时，
 * 以及下一卷查询未完成时的等待。
 *
 * 这里只维护状态和定时器；绘制、打开下一本和「最后一章」提示都交给 [Host]。
 * 下一卷的“书名”和“是否查完”必须由宿主作为一个原子快照推过来，否则会出现
 * “查完了但没书”和“书到了但查询还没结束”之间的半状态，导致续读卡住或误报。
 */
internal class ReaderNextPrompt(
    private val scheduler: NextPromptScheduler,
    private val host: Host,
) {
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
            scheduler.postDelayed(this, 1000L)
        }
    }

    /**
     * 读到末章末尾：有下一卷就进入 3 秒倒计时，没有就提示最后一章。
     *
     * 自动滚屏和手动翻页都走这里——「合集内续读」就是读完一卷自动接下一卷，
     * 只在自动滚屏里生效等于大部分人都用不到。下一卷还在后台查时保持等待，
     * 查询结果到了由 [acceptNext] 接着决定倒计时或“最后一章”；不再用一个很短的
     * 超时把慢查询误判成“没有下一卷”，否则结果晚到后按钮出现但自动续读已经丢了。
     *
     * @param continueAuto 下一卷是否继续自动滚屏（自动滚屏读完时为 true，
     * 手动翻页读完时为 false，避免突然自己滚起来）。
     */
    fun prompt(continueAuto: Boolean) {
        cancel()
        this.continueAuto = continueAuto
        if (!host.hasNext()) {
            if (!host.isNextResolved()) waiting = true
            else host.reportNoNext()
            return
        }
        countdown = COUNTDOWN_SECONDS
        scheduler.postDelayed(tick, 1000L)
        host.refreshReader()
    }

    /**
     * 下一卷快照更新后调用。等待查询时，结果一到就继续倒计时或立即报告没有下一卷；
     * 正在倒计时时如果书名被更新的快照替换，重启倒计时，绝不让旧倒计时打开旧书。
     */
    fun acceptNext() {
        if (waiting) {
            if (host.hasNext()) {
                prompt(continueAuto)
            } else if (host.isNextResolved()) {
                waiting = false
                host.reportNoNext()
            }
            return
        }
        if (countdown > 0) {
            if (host.hasNext()) prompt(continueAuto) else cancel()
        }
    }

    /** 任意触摸、返回、换书或离开页面都取消。 */
    fun cancel() {
        scheduler.removeCallbacks(tick)
        countdown = -1
        waiting = false
    }

    companion object {
        private const val COUNTDOWN_SECONDS = 3

        /** 生产入口：用 Android Handler 调度，把纯逻辑留给 Host 测试。 */
        fun using(handler: Handler, host: Host): ReaderNextPrompt =
            ReaderNextPrompt(HandlerNextPromptScheduler(handler), host)
    }
}

private class HandlerNextPromptScheduler(private val handler: Handler) : NextPromptScheduler {
    override fun postDelayed(runnable: Runnable, delayMs: Long) {
        handler.postDelayed(runnable, delayMs)
    }

    override fun removeCallbacks(runnable: Runnable) {
        handler.removeCallbacks(runnable)
    }
}
