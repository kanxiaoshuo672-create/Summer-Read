package com.dsh.srbt.transfer

import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import java.util.UUID

/**
 * 传输诊断事件的内存环形缓冲与耗时记账。
 *
 * 设计约束：
 * - 只在任务状态变化时写入事件，不在每个分块/ACK 上同步落盘；
 * - 耗时使用单调时钟，墙钟只用于展示；
 * - 等待 ACCEPT 的 [TaskState.WAITING_ACCEPT] 不计入实际传输耗时；
 * - 未测量时耗时字段为 null，不把 0 当作“未记录”的默认值；
 * - runId 为 FSC 每次测试建立独立边界，历史任务不会混入本次测试。
 */
internal class TransferDiagnostics(
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val capacity: Int = 256,
) {
    private class Timing(
        var attemptStartedMono: Long = -1L,
        var accumulatedMs: Long = 0L,
        var baseTotalMs: Long = 0L,
        var measuredAttempts: Int = 0,
    )

    private val lock = Any()
    private val events = ArrayDeque<TransferDiagnosticEvent>()
    private val timings = HashMap<String, Timing>()

    @Volatile
    private var runId: String? = null

    fun beginRun(id: String? = null): String = synchronized(lock) {
        val next = id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        runId = next
        next
    }

    fun endRun() {
        runId = null
    }

    fun currentRunId(): String? = runId

    fun events(): List<TransferDiagnosticEvent> = synchronized(lock) { events.toList() }

    fun events(runId: String): List<TransferDiagnosticEvent> =
        synchronized(lock) { events.filter { it.runId == runId } }

    fun clear() {
        synchronized(lock) {
            events.clear()
            timings.clear()
        }
    }

    /**
     * 记录一次任务状态变化。相同状态直接返回 null；调用方应只在状态变化时调用。
     */
    fun onTransition(
        previous: TransferTask,
        current: TransferTask,
        channel: String?,
        attemptId: String?,
        exceptionCategory: String?,
        reasonCode: TransferReasonCode?,
    ): TransferDiagnosticEvent? {
        if (previous.state == current.state) return null
        synchronized(lock) {
            val timing = timings.getOrPut(current.id) {
                Timing(baseTotalMs = previous.totalDurationMs ?: 0L)
            }
            val nowMono = monotonicMs()
            val occurred = wallClock()
            if (previous.state != TaskState.TRANSFERRING && current.state == TaskState.TRANSFERRING) {
                timing.attemptStartedMono = nowMono
            }
            var attemptElapsed: Long? = null
            if (previous.state == TaskState.TRANSFERRING &&
                current.state != TaskState.TRANSFERRING &&
                timing.attemptStartedMono >= 0L
            ) {
                attemptElapsed = (nowMono - timing.attemptStartedMono).coerceAtLeast(0L)
                timing.accumulatedMs += attemptElapsed
                timing.measuredAttempts++
                timing.attemptStartedMono = -1L
            }
            val total = if (timing.measuredAttempts > 0 || timing.baseTotalMs > 0L) {
                timing.baseTotalMs + timing.accumulatedMs
            } else {
                null
            }
            val event = TransferDiagnosticEvent(
                taskId = current.id,
                direction = current.direction,
                state = current.state,
                previousState = previous.state,
                channel = channel,
                occurredAt = occurred,
                confirmedOffset = current.confirmedOffset,
                size = current.size,
                exceptionCategory = exceptionCategory,
                reasonCode = reasonCode,
                attemptId = attemptId,
                runId = runId,
                attemptElapsedMs = attemptElapsed,
                totalElapsedMs = total,
                startedAt = current.startedAt,
                finishedAt = current.finishedAt,
            )
            events.addLast(event)
            while (events.size > capacity) events.removeFirst()
            return event
        }
    }
}
