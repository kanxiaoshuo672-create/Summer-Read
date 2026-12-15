package com.dsh.watchreader.reading

import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PendingChunkState
import com.dsh.watchreader.data.preferences.PendingReadingChunk
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.dsh.watchreader.data.ReadingDays
import java.time.ZonedDateTime

/** 待结算日志容量保护、状态流转、失败重试和幂等重放。 */
class ReadingJournalSafetyTest {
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

    private fun coordinator() = ReaderSessionCoordinator(
        "a.txt", stores.statistics, stores.sessions, ReadingSessionClock({ uptime }, { wall }),
    ) { "chunk-${fake.commits}-${uptime}" }

    @Test
    fun moreThanThirtyTwoPendingChunksAreAllKeptAndProtectionIsVisible() {
        val chunks = (1..40).map { index ->
            PendingReadingChunk("id-$index", "a.txt", 5, wall + index)
        }
        for (chunk in chunks) assertTrue(stores.sessions.appendPending(chunk))
        val pending = stores.sessions.pendingChunks()
        assertEquals(40, pending.size)
        assertEquals(chunks.map { it.id }, pending.map { it.id })
        assertTrue(stores.sessions.protectionActive())
    }

    @Test
    fun processingStateSurvivesAndIsRetriedExactlyOnce() {
        val chunk = PendingReadingChunk(
            id = "recover-1",
            book = "a.txt",
            seconds = 7,
            startWallMs = wall,
            percent = 10,
            progressDelta = 2,
            state = PendingChunkState.PROCESSING,
        )
        assertTrue(stores.sessions.appendPending(chunk))
        val session = coordinator()
        assertTrue(session.start())
        assertEquals(7, stores.statistics.totalSeconds())
        assertEquals(2, stores.statistics.dayBookStats().single().progress)
        assertTrue(stores.sessions.pendingChunks().isEmpty())
        // 已完成清理的 chunk 再次提交也不能重复累计。
        assertTrue(stores.statistics.recordReading("a.txt", 7, wall, "recover-1", percent = 10, progressDelta = 2))
        assertEquals(7, stores.statistics.totalSeconds())
        assertTrue(session.end())
    }

    @Test
    fun failedStatisticsWriteKeepsJournalAndNextAttemptSettlesIt() {
        val session = coordinator()
        session.open()
        assertTrue(session.start())
        val before = fake.commits
        fake.failCommitAt = before + 2 // 1: 写日志, 2: 统计事务失败
        uptime += 10_000
        wall += 10_000
        assertFalse(session.checkpointReadingSession())
        assertEquals(0, stores.statistics.totalSeconds())
        val pending = stores.sessions.pendingChunks()
        assertEquals(1, pending.size)
        assertEquals(PendingChunkState.PROCESSING, pending.single().state)
        assertEquals(10, session.readingSeconds(0))
        // 下一次 checkpoint 处理遗留日志，不需要重新产生同一段时长。
        assertTrue(session.checkpointReadingSession())
        assertEquals(10, stores.statistics.totalSeconds())
        assertTrue(stores.sessions.pendingChunks().isEmpty())
        assertTrue(session.end())
    }

    @Test
    fun failedJournalCleanupLeavesCommittedRecordForStartupRecovery() {
        val session = coordinator()
        session.open()
        assertTrue(session.start())
        val before = fake.commits
        fake.failCommitAt = before + 3 // 日志、统计、清理三段；清理提交失败
        uptime += 10_000
        wall += 10_000
        assertTrue("统计已经一致，清理失败不应报告时长丢失", session.checkpointReadingSession())
        assertEquals(10, stores.statistics.totalSeconds())
        assertEquals(1, stores.sessions.pendingChunks().size)
        assertEquals(PendingChunkState.COMMITTED, stores.sessions.pendingChunks().single().state)
        // 进程在此刻终止，不经过正常 end；模拟下一次启动：只清理日志，不重复累计。
        ReadingSessionRegistry.resetForTest()
        val restarted = coordinator()
        assertTrue(restarted.start())
        assertEquals(10, stores.statistics.totalSeconds())
        assertTrue(stores.sessions.pendingChunks().isEmpty())
        assertTrue(restarted.end())
    }

    @Test
    fun checkpointAcrossMidnightSplitsTheSameSessionByDay() {
        val zone = ReadingDays.zone()
        val midnight = ZonedDateTime.of(2026, 12, 9, 23, 59, 30, 0, zone).toInstant().toEpochMilli()
        uptime = 1_000L
        wall = midnight
        val session = coordinator()
        session.open()
        assertTrue(session.start())
        uptime += 90_000
        wall += 90_000
        assertTrue(session.checkpointReadingSession())
        assertEquals(30, stores.statistics.daySeconds("2026-12-09"))
        assertEquals(60, stores.statistics.daySeconds("2026-12-10"))
        assertEquals(90, stores.statistics.totalSeconds())
        assertTrue(session.end())
    }

    @Test
    fun newSessionStillTimesWhileAnOldChunkCannotSettle() {
        assertTrue(stores.statistics.recordReading("a.txt", 5, wall, "older", wall + 5_000))
        assertTrue(stores.sessions.appendPending(
            PendingReadingChunk("stuck", "a.txt", 11, wall),
        ))
        fake.failAllCommits = true
        val session = coordinator()
        assertTrue("旧日志失败应保留，但不能阻止新会话开始计时", session.start())
        assertTrue(session.isRunning())
        assertEquals(1, stores.sessions.pendingChunks().size)
        assertEquals(5, stores.statistics.totalSeconds())
    }
}
