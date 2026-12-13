package com.dsh.watchreader.ui.reader

/**
 * 排版请求的异步协调：请求序号、过期回调丢弃和跳章缓冲。
 *
 * 排版由 ViewModel 在后台完成，`applyLayout` 回调可能在切章、书签跳转或字号变化
 * 之后才到达。ReaderView 里原来用「把 chapterLayout 置空」隐式表达这件事，这里改成
 * 显式的请求序号：旧请求的回调一律丢弃，跳转目标先缓冲，排版完成后再消费一次。
 */
internal class ReaderLayoutCoordinator {
    private var generation = 0
    private var awaiting = false
    private var jumpBuffered = false
    private var jumpOffset = 0

    /** 开始一次新的排版请求；之前尚未返回的回调随之失效，返回值是该请求的序号。 */
    fun beginRequest(): Int {
        generation++
        awaiting = true
        return generation
    }

    /** 离开/暂停时取消：迟到的回调不再改变视口状态。 */
    fun cancel() {
        generation++
        awaiting = false
    }

    /**
     * 消费一次排版结果。
     *
     * @return true 表示这是当前请求的结果；false 表示已过期或已取消，调用方应忽略。
     */
    fun consumeApply(token: Int): Boolean {
        if (!awaiting || token != generation) return false
        awaiting = false
        return true
    }

    /** 跳章/书签定位：目标先缓冲，等排版完成后再换算成滚动位置。 */
    fun bufferJump(offset: Int) {
        jumpBuffered = true
        jumpOffset = offset
    }

    /** 取出一次跳转目标；没有缓冲跳转时使用 model 记录的当前位置。 */
    fun consumeJumpOffset(fallback: Int): Int {
        val value = if (jumpBuffered) jumpOffset else fallback
        jumpBuffered = false
        return value
    }
}
