package com.dsh.watchreader

import org.junit.Assert.assertTrue

/**
 * 有界轮询等待，仅用于验证外部线程/真实调度器上的完成条件。
 *
 * 调用方必须传入会最终稳定的条件；超时会以明确消息失败，而不是静默继续。
 * 能使用可控调度器的测试不应依赖本辅助。
 */
internal fun waitUntil(
    description: String = "condition",
    timeoutMs: Long = 5_000,
    condition: () -> Boolean,
) {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
    while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
    assertTrue("$description was not reached before timeout", condition())
}
