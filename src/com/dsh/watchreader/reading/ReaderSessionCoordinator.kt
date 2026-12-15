package com.dsh.watchreader.reading

import com.dsh.watchreader.data.preferences.PendingChunkState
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
 * 只做同步状态机。计时仍完全使用原有 ReadingSessionClock。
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

    /** 连续向前的进度高水位；回看/跳转只更新基线，不产生负数或跳读字数。 */
    private var progressHighWater: Int? = null
    private var pendingProgressDelta = 0
    private var jumpPending = false
    private var stableBookId: String = ""

    /**
     * 菜单每帧都会读取展示时长；不能在绘制路径里解析 SharedPreferences JSON。
     * 日志只在启动/结算时同步一次，正常情况下这里为空。
     */
    private var journal: List<PendingReadingChunk> = sessions.pendingChunks()
        .filterNot { statistics.isSettled(it.id) }

    /**
     * 阅读页保存进度时调用；不写盘，只在结算时带上当前百分比。
     * 正常滚动产生的连续进度会累计，回看不会让累计值为负。
     */
    fun notePercent(percent: Int) {
        if (percent !in 0..100) return
        synchronized(lock) {
            positionPercent = percent
            val high = progressHighWater ?: storedLastPercent() ?: percent
            if (percent > high && !jumpPending && percent - high <= MAX_PROGRESS_STEP) {
                pendingProgressDelta += percent - high
            }
            progressHighWater = maxOf(high, percent)
            jumpPending = false
        }
    }

    /** 跳章、打开书签、拖动进度等显式跳转：更新基线但不把中间内容算作已读。 */
    fun markJump() {
        synchronized(lock) { jumpPending = true }
    }

    /** 打开书籍：只记录最近阅读和会话标记，不启动计时。 */
    fun open(): Boolean = sessions.start(book)

    /** 开始/恢复计时；会先尝试重放遗留增量。旧日志失败只记录保留，不阻塞新会话。 */
    fun start(): Boolean = synchronized(lock) {
        if (clock.isRunning()) {
            if (registered) return true
            if (!ReadingSessionRegistry.register(this)) return false
            registered = true
            return true
        }
        // 旧日志结算失败不能阻止当前会话开始计时；新时长会继续写入日志，
        // 并由每次 checkpoint 重试结算，避免“一次失败导致之后完全不计时”。
        persistUnwrittenLocked()
        recoverLocked()
        if (stableBookId.isBlank()) {
            stableBookId = statistics.bookIdFor(book).orEmpty()
        }
        if (!baselineWritten && positionPercent in 0..100) {
            if (statistics.ensureLastPercent(book, positionPercent)) baselineWritten = true
        }
        val stored = storedLastPercent()
        val current = positionPercent.takeIf { it in 0..100 }
        progressHighWater = listOfNotNull(progressHighWater, stored, current).maxOrNull()
        refreshJournalLocked()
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
            if (counted.add(chunk.id)) pending += chunk.seconds
        }
        for (chunk in unwritten) {
            if (counted.add(chunk.id)) pending += chunk.seconds
        }
        val total = baseSeconds.toLong() + pending + clock.currentSeconds()
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun checkpointLocked(): Boolean {
        if (!clock.isRunning()) return persistUnwrittenLocked() && recoverLocked()
        val chunk = clock.checkpoint()
        if (chunk != null && chunk.seconds > 0) unwritten.addLast(newChunk(chunk.seconds, chunk.startWallMs))
        // 先把新的增量持久化，再尝试结算；统计连续失败时日志也不会堆积在内存里。
        val persisted = persistUnwrittenLocked()
        val settled = recoverLocked()
        refreshJournalLocked()
        return persisted && settled
    }

    private fun stopLocked(): Boolean {
        val chunk = clock.stop()
        if (chunk != null && chunk.seconds > 0) {
            unwritten.addLast(newChunk(chunk.seconds, chunk.startWallMs))
        } else {
            pendingProgressDelta = 0
        }
        if (registered) {
            registered = false
            ReadingSessionRegistry.unregister(this)
        }
        val persisted = persistUnwrittenLocked()
        val settled = recoverLocked()
        refreshJournalLocked()
        return persisted && settled
    }

    private fun newChunk(seconds: Int, startWallMs: Long): PendingReadingChunk {
        val delta = pendingProgressDelta
        pendingProgressDelta = 0
        if (stableBookId.isBlank()) stableBookId = statistics.bookIdFor(book).orEmpty()
        return PendingReadingChunk(
            id = newId(),
            book = book,
            seconds = seconds,
            startWallMs = startWallMs,
            percent = positionPercent,
            bookId = stableBookId,
            progressDelta = delta.coerceIn(0, 100),
            state = PendingChunkState.PROCESSING,
        )
    }

    /**
     * 先写日志再写统计。统计写入带幂等 id，因此日志删除失败或进程在两步之间
     * 被杀都不会重复累计。进行中的增量必须先全部进入日志，之后由恢复流程结算。
     */
    private fun persistUnwrittenLocked(): Boolean {
        while (unwritten.isNotEmpty()) {
            val chunk = unwritten.first()
            if (!sessions.appendPending(chunk)) return false
            unwritten.removeFirst()
        }
        return true
    }

    private fun recoverLocked(): Boolean = ReadingSessionRecovery.recover(statistics, sessions)

    private fun storedLastPercent(): Int? {
        val id = stableBookId.ifBlank { statistics.bookIdFor(book).orEmpty() }
        if (id.isBlank()) return null
        return statistics.lastPercentById(id)
    }

    private fun refreshJournalLocked() {
        journal = sessions.pendingChunks().filterNot { statistics.isSettled(it.id) }
    }

    private companion object {
        /** 单次保存跨越过大，按跳转处理；正常翻页远小于该阈值。 */
        const val MAX_PROGRESS_STEP = 20
    }
}
