package com.dsh.watchreader.reading

import com.dsh.watchreader.data.preferences.PendingReadingChunk
import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore
import java.util.ArrayDeque
import java.util.UUID

/**
 * 一次阅读会话的协调器：计时、结算、日志重放和重复结算防护。
 *
 * 数据流固定为：
 *   ReadingViewModel -> ReaderSessionCoordinator -> ReadingSessionClock
 *                                              -> ReadingStatisticsStore
 *
 * 没有协程调度在这里：checkpoint 循环由 ViewModel 的 scope 驱动，协调器本身
 * 只做同步状态机，便于 host-JVM 测试 Activity 重建、跨天和重复结算。
 */
internal class ReaderSessionCoordinator(
    private val book: String,
    private val statistics: ReadingStatisticsStore,
    private val sessions: ReadingSessionStore,
    private val clock: ReadingSessionClock = ReadingSessionClock(),
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ReadingSessionCheckpoint {
    private val lock = Any()
    private val unwritten = ArrayDeque<PendingReadingChunk>()
    private var registered = false
    private var baselineWritten = false

    /** 阅读页每次保存进度时顺手更新；结算时带进增量日志，用来估算当天字数。 */
    @Volatile
    private var positionPercent = -1

    /**
     * 菜单每帧都会读取展示时长；不能在绘制路径里解析 SharedPreferences JSON。
     * 日志只在启动/结算时同步一次，正常情况下这里为空。
     */
    private var journal: List<PendingReadingChunk> = sessions.pendingChunks()

    /** 阅读页保存进度时调用；不写盘，只在结算时带上当前百分比。 */
    fun notePercent(percent: Int) {
        if (percent in 0..100) positionPercent = percent
    }

    /** 打开书籍：只记录最近阅读和会话标记，不启动计时。 */
    fun open(): Boolean = sessions.start(book)

    /** 开始/恢复计时；会先重放上次崩溃遗留的增量。返回 false 表示结算未确认。 */
    fun start(): Boolean = synchronized(lock) {
        if (clock.isRunning()) {
            if (registered) return true
            if (!ReadingSessionRegistry.register(this)) return false
            registered = true
            return true
        }
        val recovered = recoverLocked() && flushUnwrittenLocked()
        if (!baselineWritten && positionPercent in 0..100) {
            statistics.ensureLastPercent(book, positionPercent)
            baselineWritten = true
        }
        refreshJournalLocked()
        if (!recovered) return false
        if (!registered) {
            // 先占住全局唯一计时槽，再启动时钟；两个书籍同时 start 时后一个失败，
            // 不会出现“两个会话都在计时、备份只结算其中一个”的静默丢时长。
            if (!ReadingSessionRegistry.register(this)) return false
            registered = true
        }
        if (clock.start()) return true
        ReadingSessionRegistry.unregister(this)
        registered = false
        return false
    }

    fun isRunning(): Boolean = synchronized(lock) { clock.isRunning() }

    /** 暂停/退到后台：结算并停止计时，但保留“最近阅读”标记。 */
    fun pause(): Boolean = synchronized(lock) { stopLocked() }

    /** 离开阅读器：结算并清除会话标记。 */
    fun end(): Boolean = synchronized(lock) {
        val settled = stopLocked()
        sessions.stop()
        settled
    }

    override fun checkpointReadingSession(): Boolean = synchronized(lock) {
        checkpointLocked()
    }

    /** 已落盘时长 + 尚未落盘的日志/当前会话，供菜单展示。 */
    fun readingSeconds(baseSeconds: Int): Int = synchronized(lock) {
        var pending = 0L
        val counted = HashSet<String>()
        for (chunk in journal) {
            if (statistics.isSettled(chunk.id)) continue
            counted.add(chunk.id)
            pending += chunk.seconds
        }
        for (chunk in unwritten) {
            if (counted.add(chunk.id)) pending += chunk.seconds
        }
        val total = baseSeconds.toLong() + pending + clock.currentSeconds()
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun checkpointLocked(): Boolean {
        if (!clock.isRunning()) return recoverLocked() && flushUnwrittenLocked()
        val chunk = clock.checkpoint()
        if (chunk != null && chunk.seconds > 0) {
            unwritten.addLast(
                PendingReadingChunk(newId(), book, chunk.seconds, chunk.startWallMs, positionPercent),
            )
        }
        val settled = recoverLocked() && flushUnwrittenLocked()
        refreshJournalLocked()
        return settled
    }

    private fun stopLocked(): Boolean {
        val chunk = clock.stop()
        if (chunk != null && chunk.seconds > 0) {
            unwritten.addLast(
                PendingReadingChunk(newId(), book, chunk.seconds, chunk.startWallMs, positionPercent),
            )
        }
        if (registered) {
            registered = false
            ReadingSessionRegistry.unregister(this)
        }
        val settled = recoverLocked() && flushUnwrittenLocked()
        refreshJournalLocked()
        return settled
    }

    /**
     * 先写日志再写统计。统计写入带幂等 id，因此日志删除失败或进程在两步之间
     * 被杀都不会重复累计。
     */
    private fun flushUnwrittenLocked(): Boolean {
        while (unwritten.isNotEmpty()) {
            val chunk = unwritten.first()
            if (!sessions.appendPending(chunk)) return false
            if (!statistics.recordReading(
                    book, chunk.seconds, chunk.startWallMs, chunk.id, percent = chunk.percent,
                )
            ) return false
            // 统计已经确认落盘，日志清理失败可以留到下次重放；此时返回 true，
            // 因为备份看到的数据已经是一致的。
            sessions.removePending(chunk.id)
            unwritten.removeFirst()
            // 同 id 的持久化日志可能与本条重复，删除由 removePending 完成。
        }
        return true
    }

    private fun recoverLocked(): Boolean =
        ReadingSessionRecovery.recover(statistics, sessions)

    private fun refreshJournalLocked() {
        journal = sessions.pendingChunks()
    }
}
