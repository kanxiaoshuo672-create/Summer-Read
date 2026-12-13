package com.dsh.srbt.link

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 握手超时的统一实现：到点关闭 socket 以解除阻塞读取。
 *
 * 只负责“到点关一次”，不管理线程生命周期之外的资源；调用方必须在 finally 里
 * 执行返回的取消函数。
 */
internal object LinkDeadline {
    fun arm(timeoutMs: Long, fired: AtomicBoolean, close: () -> Unit): () -> Unit {
        val cancelled = AtomicBoolean(false)
        val thread = Thread({
            try {
                Thread.sleep(timeoutMs)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (cancelled.get()) return@Thread
            if (fired.compareAndSet(false, true)) {
                runCatching { close() }
            }
        }, "srbt-timeout")
        thread.isDaemon = true
        thread.start()
        return { cancelled.set(true) }
    }
}
