package com.dsh.watchreader.reading

import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PendingReadingChunk
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Test

class ReaderSessionCoordinatorTest {
    private var uptime = 1_000L
    private var wall = 1_000L
    private val fake = FakeSharedPreferences()
    private val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))

    @Before
    fun resetRegistry() {
        ReadingSessionRegistry.resetForTest()
    }

    @After
    fun clearRegistry() {
        ReadingSessionRegistry.resetForTest()
    }

    private fun coordinator(
        clock: ReadingSessionClock = ReadingSessionClock({ uptime }, { wall }),
    ) = ReaderSessionCoordinator("a.txt", stores.statistics, stores.sessions, clock) {
        "chunk-${fake.commits}-${uptime}"
    }

    @Test
    fun startCheckpointAndEndSettleExactlyOnce() {
        val session = coordinator()
        assertTrue(session.open())
        assertTrue(session.start())
        assertTrue("duplicate start is an idempotent no-op", session.start())

        uptime += 61_000
        wall += 61_000
        assertTrue(session.checkpointReadingSession())
        assertEquals(61, stores.statistics.totalSeconds())
        assertEquals(61, stores.statistics.bookSeconds("a.txt"))
        assertEquals(61, session.readingSeconds(stores.statistics.bookSeconds("a.txt")))

        assertTrue(session.checkpointReadingSession())
        assertEquals("empty checkpoint must not add time", 61, stores.statistics.totalSeconds())
        assertTrue(session.end())
        assertEquals(61, stores.statistics.totalSeconds())
        assertNull(stores.sessions.resumeBook())
    }

    @Test
    fun pauseKeepsResumeMarkerAndResumeStartsANewSegment() {
        val session = coordinator()
        session.open()
        session.start()
        uptime += 10_000
        wall += 10_000
        assertTrue(session.pause())
        assertEquals(10, stores.statistics.totalSeconds())
        assertEquals("a.txt", stores.sessions.resumeBook())

        uptime += 10_000
        wall += 10_000
        assertTrue(session.start())
        uptime += 7_000
        wall += 7_000
        assertTrue(session.end())
        assertEquals(17, stores.statistics.totalSeconds())
        assertNull(stores.sessions.resumeBook())
    }

    @Test
    fun crashBetweenJournalAndStatisticsReplaysWithoutDoubleCount() {
        val first = coordinator()
        first.open()
        first.start()
        uptime += 10_000
        wall += 10_000
        // 第一次 commit 写日志，第二次 commit 模拟统计写失败。
        fake.failCommitAt = fake.commits + 2
        assertFalse(first.checkpointReadingSession())
        assertEquals(0, stores.statistics.totalSeconds())
        assertEquals(1, stores.sessions.pendingChunks().size)
        assertEquals("persisted and in-memory copies must not double count", 10, first.readingSeconds(0))

        // 模拟进程重启：旧进程的全局计时槽不会保留。
        ReadingSessionRegistry.resetForTest()
        val second = coordinator(ReadingSessionClock({ uptime }, { wall }))
        assertTrue(second.start())
        assertEquals(10, stores.statistics.totalSeconds())
        assertTrue(stores.sessions.pendingChunks().isEmpty())
        second.end()
        assertEquals(10, stores.statistics.totalSeconds())
    }

    @Test
    fun alreadySettledJournalEntryIsRemovedWithoutAddingAgain() {
        assertTrue(stores.statistics.recordReading("a.txt", 12, wall, "same-id", wall + 12_000))
        assertTrue(stores.sessions.appendPending(PendingReadingChunk("same-id", "a.txt", 12, wall)))

        val session = coordinator()
        assertTrue(session.start())
        assertEquals(12, stores.statistics.totalSeconds())
        assertTrue(stores.sessions.pendingChunks().isEmpty())
        session.end()
        assertEquals(12, stores.statistics.totalSeconds())
    }

    @Test
    fun secondConcurrentSessionIsRejectedUntilFirstEnds() {
        val first = coordinator()
        assertTrue(first.open())
        assertTrue(first.start())

        val second = ReaderSessionCoordinator(
            "b.txt",
            stores.statistics,
            stores.sessions,
            ReadingSessionClock({ uptime }, { wall }),
        ) { "second-${fake.commits}" }
        assertTrue(second.open())
        assertFalse("only one timer may own the registry", second.start())
        assertTrue(first.isRunning())

        assertTrue(first.end())
        assertTrue(second.start())
        uptime += 5_000
        wall += 5_000
        assertTrue(second.end())
        assertEquals(5, stores.statistics.bookSeconds("b.txt"))
    }

    @Test
    fun readingSecondsCountsJournalAndCurrentSegmentWithoutOverflow() {
        assertTrue(stores.statistics.recordReading("a.txt", 20, wall, "old", wall + 20_000))
        assertTrue(stores.sessions.appendPending(PendingReadingChunk("pending", "a.txt", 5, wall)))
        val session = coordinator()
        session.open()
        session.start()
        uptime += 3_000
        wall += 3_000
        assertEquals(28, session.readingSeconds(stores.statistics.bookSeconds("a.txt")))
        session.end()
    }
}
