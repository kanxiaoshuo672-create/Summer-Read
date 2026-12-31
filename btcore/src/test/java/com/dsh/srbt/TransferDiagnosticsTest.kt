package com.dsh.srbt

import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.transfer.TransferDiagnostics
import com.dsh.srbt.transfer.TransferReasonCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 单调耗时、续传累计耗时、runId 边界与“未测量不等于 0”的规则。 */
class TransferDiagnosticsTest {
    private var mono = 1_000L
    private var wall = 10_000L
    private val diagnostics = TransferDiagnostics(
        wallClock = { wall },
        monotonicMs = { mono },
        capacity = 16,
    )

    @Test
    fun waitingForAcceptIsNotCountedAsTransferTime() {
        val queued = task(TaskState.QUEUED)
        val transferring = task(TaskState.TRANSFERRING)
        val completed = task(TaskState.COMPLETED)

        diagnostics.onTransition(queued, transferring, "BLE L2CAP", "c#1", null, null)
        val waiting = diagnostics.events().last()
        assertNull("开始传输但尚未结束时不能伪造 0ms", waiting.attemptElapsedMs)

        mono = 6_000L
        val done = diagnostics.onTransition(transferring, completed, "BLE L2CAP", "c#1", null, null)
        assertNotNull(done)
        assertEquals(5_000L, done!!.attemptElapsedMs)
        // 从 TRANSFERRING 才计时，前面等待 ACCEPT 的时间不计入。
        assertEquals(5_000L, done.totalElapsedMs)
    }

    @Test
    fun resumeKeepsAttemptAndTotalDurationsSeparate() {
        val queued = task(TaskState.QUEUED)
        val transferring = task(TaskState.TRANSFERRING)
        val interrupted = task(TaskState.INTERRUPTED)
        val completed = task(TaskState.COMPLETED)

        diagnostics.onTransition(queued, transferring, null, "c#1", null, null)
        mono = 3_000L
        val first = diagnostics.onTransition(transferring, interrupted, null, "c#1", null, TrafficCode.LINK)!!
        assertEquals(2_000L, first.attemptElapsedMs)
        assertEquals(2_000L, first.totalElapsedMs)

        mono = 4_000L
        diagnostics.onTransition(interrupted, transferring, null, "c#2", null, null)
        mono = 6_000L
        val second = diagnostics.onTransition(transferring, completed, null, "c#2", null, null)!!
        assertEquals(2_000L, second.attemptElapsedMs)
        assertEquals(4_000L, second.totalElapsedMs)
    }

    @Test
    fun runIdBoundarySeparatesTestRunsAndHistory() {
        val run1 = diagnostics.beginRun("run-1")
        val first = diagnostics.onTransition(
            task(TaskState.QUEUED), task(TaskState.FAILED), null, null, null, TransferReasonCode.UNKNOWN,
        )!!
        assertEquals(run1, first.runId)

        val run2 = diagnostics.beginRun()
        val second = diagnostics.onTransition(
            task(TaskState.QUEUED), task(TaskState.FAILED), null, null, null, TransferReasonCode.UNKNOWN,
        )!!
        assertEquals(run2, second.runId)
        assertTrue(second.runId != first.runId)
        assertEquals(1, diagnostics.events("run-1").size)
        assertEquals(1, diagnostics.events(run2).size)
        diagnostics.endRun()
        val historical = diagnostics.onTransition(
            task(TaskState.QUEUED), task(TaskState.FAILED), null, null, null, TransferReasonCode.UNKNOWN,
        )!!
        assertNull(historical.runId)
    }

    private object TrafficCode {
        val LINK = TransferReasonCode.LINK_DISCONNECTED
    }

    private fun task(state: TaskState) = TransferTask(
        id = "task-1",
        direction = TaskDirection.SEND,
        peerId = "peer",
        peerName = "Phone",
        fileName = "book.txt",
        size = 1_000,
        sha256 = "a".repeat(64),
        state = state,
    )
}
