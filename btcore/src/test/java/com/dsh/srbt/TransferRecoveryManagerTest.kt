package com.dsh.srbt

import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.transfer.TransferRecoveryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 断点续传与重试规则是纯逻辑：哪些任务能自动续传、重试时失败原因是什么。
 */
class TransferRecoveryManagerTest {
    private fun task(
        id: String = "task-1",
        direction: TaskDirection = TaskDirection.SEND,
        state: TaskState = TaskState.QUEUED,
        path: String? = "/tmp/book.txt",
        sha: String = "a".repeat(64),
        size: Long = 1024,
    ) = TransferTask(
        id = id,
        direction = direction,
        peerId = "device-b",
        peerName = "Watch",
        fileName = "book.txt",
        size = size,
        sha256 = sha,
        state = state,
        localPath = path,
    )

    @Test
    fun onlyQueuedOrInterruptedSendsAreResumable() {
        val tasks = listOf(
            task("queued", state = TaskState.QUEUED),
            task("interrupted", state = TaskState.INTERRUPTED),
            task("failed", state = TaskState.FAILED),
            task("completed", state = TaskState.COMPLETED),
            task("cancelled", state = TaskState.CANCELLED),
            task("paused", state = TaskState.PAUSED),
            task("receive", direction = TaskDirection.RECEIVE, state = TaskState.INTERRUPTED),
        )

        val ids = TransferRecoveryManager.resumableSends(tasks).map { it.id }
        assertEquals(listOf("queued", "interrupted"), ids)
    }

    @Test
    fun retryRequeuesPreparedSend() {
        val action = TransferRecoveryManager.retryAction(task(), sourceAvailable = true)
        assertEquals(TransferRecoveryManager.RetryAction.REQUEUE, action)
    }

    @Test
    fun retryReportsMissingSourceOrUnfinishedPreparation() {
        assertEquals(
            TransferRecoveryManager.RetryAction.FAIL_SOURCE_MISSING,
            TransferRecoveryManager.retryAction(task(path = null), sourceAvailable = true),
        )
        assertEquals(
            TransferRecoveryManager.RetryAction.FAIL_SOURCE_MISSING,
            TransferRecoveryManager.retryAction(task(), sourceAvailable = false),
        )
        assertEquals(
            TransferRecoveryManager.RetryAction.FAIL_NOT_PREPARED,
            TransferRecoveryManager.retryAction(task(sha = "short"), sourceAvailable = true),
        )
        assertEquals(
            TransferRecoveryManager.RetryAction.FAIL_NOT_PREPARED,
            TransferRecoveryManager.retryAction(task(size = -1), sourceAvailable = true),
        )
    }

    @Test
    fun onlyFinishedTasksCanBeDeleted() {
        listOf(TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED).forEach {
            assertTrue("$it should be deletable", TransferRecoveryManager.canDelete(it))
        }
        listOf(
            TaskState.PREPARING, TaskState.QUEUED, TaskState.WAITING_ACCEPT, TaskState.TRANSFERRING,
            TaskState.PAUSED, TaskState.INTERRUPTED,
        ).forEach {
            assertFalse("$it must be cancelled first", TransferRecoveryManager.canDelete(it))
        }
    }

    @Test
    fun receiveTasksAreNotHandledAsSends() {
        val receive = task(direction = TaskDirection.RECEIVE)
        assertEquals(TransferRecoveryManager.RetryAction.IGNORE, TransferRecoveryManager.retryAction(receive, true))
        assertTrue(TransferRecoveryManager.resumableSends(listOf(receive)).isEmpty())
    }
}
