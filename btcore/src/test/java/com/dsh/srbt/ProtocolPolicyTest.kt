package com.dsh.srbt

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtProtocolException
import com.dsh.srbt.model.BtProtocolVersion
import com.dsh.srbt.model.BtReconnectPolicy
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 手机端与手表端共用的协议版本和自动重连策略。 */
class ProtocolPolicyTest {
    private fun task(state: TaskState) = TransferTask(
        id = "task",
        direction = TaskDirection.SEND,
        peerId = "peer",
        peerName = "Peer",
        fileName = "a.txt",
        size = 1,
        sha256 = "0".repeat(64),
        state = state,
    )

    @Test
    fun protocolVersionHasOneCanonicalDecision() {
        assertTrue(BtProtocolVersion.isCompatible(BtConstants.PROTOCOL_VERSION))
        assertFalse(BtProtocolVersion.isCompatible(BtConstants.PROTOCOL_VERSION + 1))
        try {
            BtProtocolVersion.requireCompatible(BtConstants.PROTOCOL_VERSION + 1)
            fail("incompatible protocol must be rejected")
        } catch (_: BtProtocolException) {
        }
    }

    @Test
    fun reconnectOnlyForUnfinishedTasksWithinAttemptLimit() {
        assertTrue(BtReconnectPolicy.shouldReconnect(false, "AA", listOf(task(TaskState.TRANSFERRING)), 0))
        assertTrue(BtReconnectPolicy.shouldReconnect(false, "AA", listOf(task(TaskState.INTERRUPTED)), 0))
        assertFalse(BtReconnectPolicy.shouldReconnect(true, "AA", listOf(task(TaskState.QUEUED)), 0))
        assertFalse(BtReconnectPolicy.shouldReconnect(false, null, listOf(task(TaskState.QUEUED)), 0))
        assertFalse(BtReconnectPolicy.shouldReconnect(false, "AA", listOf(task(TaskState.COMPLETED)), 0))
        assertFalse(
            BtReconnectPolicy.shouldReconnect(
                false, "AA", listOf(task(TaskState.QUEUED)), BtConstants.RECONNECT_ATTEMPTS,
            ),
        )
    }

    @Test
    fun startupResumeDoesNotTreatCompletedOrPausedTasksAsUnfinished() {
        assertTrue(BtReconnectPolicy.shouldResumeOnStart(listOf(task(TaskState.WAITING_ACCEPT))))
        assertFalse(BtReconnectPolicy.shouldResumeOnStart(listOf(task(TaskState.COMPLETED))))
        assertFalse(BtReconnectPolicy.shouldResumeOnStart(listOf(task(TaskState.PAUSED))))
    }
}
