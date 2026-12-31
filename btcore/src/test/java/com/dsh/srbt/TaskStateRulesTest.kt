package com.dsh.srbt

import com.dsh.srbt.model.TaskState
import com.dsh.srbt.transfer.TaskStateRules
import org.junit.Assert.assertEquals
import org.junit.Test

/** 任务状态迁移规则：取消/完成/暂停不得被迟到回调改写。 */
class TaskStateRulesTest {
    private fun resolve(from: TaskState, to: TaskState, evidence: TaskStateRules.Evidence = TaskStateRules.Evidence.NONE) =
        TaskStateRules.resolve(from, to, evidence)

    @Test
    fun cancelledTaskNeverReturnsToQueueOrInterrupted() {
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.QUEUED))
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.INTERRUPTED))
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.WAITING_ACCEPT))
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.TRANSFERRING))
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.FAILED))
    }

    @Test
    fun verifiedEvidenceCanConvertCancelledToCompleted() {
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.COMPLETED))
        assertEquals(
            TaskState.COMPLETED,
            resolve(TaskState.CANCELLED, TaskState.COMPLETED, TaskStateRules.Evidence.VERIFIED_SUCCESS),
        )
    }

    @Test
    fun completedTaskIsFinal() {
        TaskState.values().forEach { next ->
            assertEquals(TaskState.COMPLETED, resolve(TaskState.COMPLETED, next))
        }
    }

    @Test
    fun pausedTaskIsNotOverwrittenByStaleCallbacks() {
        assertEquals(TaskState.PAUSED, resolve(TaskState.PAUSED, TaskState.INTERRUPTED))
        assertEquals(TaskState.PAUSED, resolve(TaskState.PAUSED, TaskState.TRANSFERRING))
        // 用户主动重试/新的 OFFER 仍可把暂停任务重新排队。
        assertEquals(TaskState.QUEUED, resolve(TaskState.PAUSED, TaskState.QUEUED))
        assertEquals(TaskState.WAITING_ACCEPT, resolve(TaskState.PAUSED, TaskState.WAITING_ACCEPT))
    }

    @Test
    fun lateAckRejectAndVerifiedFailureDoNotOverwriteDecidedState() {
        // 暂停后迟到的 ACK 不能把任务拉回传输。
        assertEquals(TaskState.PAUSED, resolve(TaskState.PAUSED, TaskState.TRANSFERRING))
        // 已取消/已完成后迟到的 REJECT（FAILED）或断连（INTERRUPTED）都不能覆盖结果。
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.FAILED))
        assertEquals(TaskState.COMPLETED, resolve(TaskState.COMPLETED, TaskState.FAILED))
        assertEquals(TaskState.CANCELLED, resolve(TaskState.CANCELLED, TaskState.INTERRUPTED))
        // 取消后迟到的 VERIFIED=true 以完成证据收敛为 COMPLETED。
        assertEquals(
            TaskState.COMPLETED,
            resolve(TaskState.CANCELLED, TaskState.COMPLETED, TaskStateRules.Evidence.VERIFIED_SUCCESS),
        )
    }

    @Test
    fun preparingTaskCanOnlyQueueFailOrCancel() {
        assertEquals(TaskState.QUEUED, resolve(TaskState.PREPARING, TaskState.QUEUED))
        assertEquals(TaskState.FAILED, resolve(TaskState.PREPARING, TaskState.FAILED))
        assertEquals(TaskState.CANCELLED, resolve(TaskState.PREPARING, TaskState.CANCELLED))
        assertEquals(TaskState.PREPARING, resolve(TaskState.PREPARING, TaskState.TRANSFERRING))
        assertEquals(TaskState.PREPARING, resolve(TaskState.PREPARING, TaskState.PAUSED))
    }

    @Test
    fun interruptedAndFailedTasksCanResumeThroughQueue() {
        assertEquals(TaskState.QUEUED, resolve(TaskState.INTERRUPTED, TaskState.QUEUED))
        assertEquals(TaskState.QUEUED, resolve(TaskState.FAILED, TaskState.QUEUED))
        assertEquals(TaskState.INTERRUPTED, resolve(TaskState.FAILED, TaskState.INTERRUPTED))
        assertEquals(TaskState.WAITING_ACCEPT, resolve(TaskState.INTERRUPTED, TaskState.WAITING_ACCEPT))
    }
}
