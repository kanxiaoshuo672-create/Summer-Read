package com.dsh.watchreader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 续读提示必须同时覆盖“下一卷已知”“查询未完成”“查询确实为空”“慢查询晚到”
 * 四种时序；9.3.7 的 2.5 秒超时会在慢查询时误报最后一章，并永久丢掉自动续读。
 */
class ReaderNextPromptTest {
    private class FakeScheduler : NextPromptScheduler {
        private data class Task(val at: Long, val sequence: Int, val runnable: Runnable)

        private val tasks = ArrayList<Task>()
        private var now = 0L
        private var sequence = 0

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            tasks.add(Task(now + delayMs, sequence++, runnable))
        }

        override fun removeCallbacks(runnable: Runnable) {
            tasks.removeAll { it.runnable === runnable }
        }

        fun advance(ms: Long) {
            val target = now + ms
            while (true) {
                val next = tasks.filter { it.at <= target }
                    .minWithOrNull(compareBy<Task> { it.at }.thenBy { it.sequence }) ?: break
                tasks.remove(next)
                now = next.at
                next.runnable.run()
            }
            now = target
        }

        fun pending(): Int = tasks.size
    }

    private class FakeHost : ReaderNextPrompt.Host {
        var next: String? = null
        var resolved = false
        var openCount = 0
        var openAuto: Boolean? = null
        var reportCount = 0
        var refreshCount = 0

        override fun hasNext(): Boolean = next != null
        override fun isNextResolved(): Boolean = resolved
        override fun openNext(auto: Boolean) {
            openCount++
            openAuto = auto
        }
        override fun refreshReader() { refreshCount++ }
        override fun reportNoNext() { reportCount++ }
    }

    private fun prompt(): Triple<ReaderNextPrompt, FakeScheduler, FakeHost> {
        val scheduler = FakeScheduler()
        val host = FakeHost()
        return Triple(ReaderNextPrompt(scheduler, host), scheduler, host)
    }

    @Test
    fun knownNextCountsDownAndOpensWithTheSameAutoMode() {
        val (prompt, scheduler, host) = prompt()
        host.next = "b"
        host.resolved = true
        prompt.prompt(true)

        assertEquals(3, prompt.remaining)
        scheduler.advance(2_999)
        assertEquals(0, host.openCount)
        scheduler.advance(1)
        assertEquals(1, host.openCount)
        assertEquals(true, host.openAuto)
        assertEquals(0, host.reportCount)
    }

    @Test
    fun pendingLookupWaitsThenStartsCountdownWhenTheBookArrives() {
        val (prompt, scheduler, host) = prompt()
        prompt.prompt(false)
        assertEquals(-1, prompt.remaining)
        assertEquals("慢查询不应靠定时器猜答案", 0, scheduler.pending())

        host.next = "b"
        host.resolved = true
        prompt.acceptNext()
        assertEquals(3, prompt.remaining)
        scheduler.advance(3_000)
        assertEquals(1, host.openCount)
        assertEquals(false, host.openAuto)
        assertEquals(0, host.reportCount)
    }

    @Test
    fun resolvedWithoutNextReportsImmediatelyInsteadOfWaiting() {
        val (prompt, scheduler, host) = prompt()
        prompt.prompt(false)
        assertEquals(0, scheduler.pending())

        host.resolved = true
        prompt.acceptNext()
        assertEquals(1, host.reportCount)
        assertEquals(-1, prompt.remaining)
    }

    @Test
    fun lateResolutionAfterALongWaitStillContinues() {
        val (prompt, scheduler, host) = prompt()
        host.resolved = false
        prompt.prompt(true)
        scheduler.advance(60_000)
        assertEquals(0, host.openCount)

        host.next = "b"
        host.resolved = true
        prompt.acceptNext()
        scheduler.advance(3_000)
        assertEquals(1, host.openCount)
        assertEquals(true, host.openAuto)
        assertEquals(0, host.reportCount)
    }

    @Test
    fun cancelStopsAStartingCountdownAndIgnoresLaterResolution() {
        val (prompt, scheduler, host) = prompt()
        host.next = "b"
        host.resolved = true
        prompt.prompt(false)
        scheduler.advance(1_000)
        prompt.cancel()
        assertEquals(-1, prompt.remaining)

        host.next = "c"
        prompt.acceptNext()
        scheduler.advance(5_000)
        assertEquals(0, host.openCount)
    }

    @Test
    fun nextChangeDuringCountdownRestartsInsteadOfOpeningTheStaleBook() {
        val (prompt, scheduler, host) = prompt()
        host.next = "b"
        host.resolved = true
        prompt.prompt(false)
        scheduler.advance(2_000)
        host.next = "c"
        prompt.acceptNext()

        assertEquals(3, prompt.remaining)
        scheduler.advance(2_999)
        assertEquals(0, host.openCount)
        scheduler.advance(1)
        assertEquals(1, host.openCount)
    }

    @Test
    fun nextDisappearingDuringCountdownCancelsIt() {
        val (prompt, scheduler, host) = prompt()
        host.next = "b"
        host.resolved = true
        prompt.prompt(false)
        scheduler.advance(1_000)
        host.next = null
        prompt.acceptNext()
        scheduler.advance(5_000)

        assertEquals(-1, prompt.remaining)
        assertEquals(0, host.openCount)
    }

    @Test
    fun standaloneBookReportsNoNextAtTheEnd() {
        val (prompt, scheduler, host) = prompt()
        host.resolved = true
        prompt.prompt(false)

        assertEquals(1, host.reportCount)
        assertEquals(0, scheduler.pending())
        assertNull(host.openAuto)
    }
}
