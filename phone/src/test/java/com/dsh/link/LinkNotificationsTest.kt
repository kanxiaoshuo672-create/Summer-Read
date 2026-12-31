package com.dsh.link

import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkNotificationsTest {
    @Test
    fun transferringSummaryShowsDirectionAndProgress() {
        assertEquals(
            "正在发送：book.txt 42%",
            LinkNotifications.activeSummary(listOf(task(TaskState.TRANSFERRING, TaskDirection.SEND, 420))),
        )
    }

    @Test
    fun pendingAcceptAndPausedHaveClearStatus() {
        assertEquals(
            "等待确认：book.txt 0%",
            LinkNotifications.activeSummary(listOf(task(TaskState.WAITING_ACCEPT, TaskDirection.RECEIVE, 0))),
        )
        assertEquals(
            "已暂停：book.txt 42%",
            LinkNotifications.activeSummary(listOf(task(TaskState.PAUSED, TaskDirection.SEND, 420))),
        )
    }

    @Test
    fun transferringTaskWinsOverWaitingTask() {
        val waiting = task(TaskState.WAITING_ACCEPT, TaskDirection.RECEIVE, 0, id = "waiting")
        val transferring = task(TaskState.TRANSFERRING, TaskDirection.SEND, 500, id = "transferring")
        assertEquals(
            "正在发送：book.txt 50%",
            LinkNotifications.activeSummary(listOf(waiting, transferring)),
        )
    }

    @Test
    fun noActiveTaskHasNoLiveSummary() {
        assertEquals(
            "",
            LinkNotifications.activeSummary(listOf(task(TaskState.COMPLETED, TaskDirection.SEND, 1000))),
        )
    }

    private fun task(
        state: TaskState,
        direction: TaskDirection,
        confirmedOffset: Long,
        id: String = "task",
    ) = TransferTask(
        id = id,
        direction = direction,
        peerId = "peer",
        peerName = "Phone",
        fileName = "book.txt",
        size = 1000,
        sha256 = "a".repeat(64),
        state = state,
        confirmedOffset = confirmedOffset,
    )
}
