package com.dsh.srbt.transfer

import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
/**
 * 断点续传与任务恢复的决策集中在这里。
 *
 * [FileTransferManager] 只负责实际的传输会话、分块与落盘；哪些任务可以自动续传、
 * 重试时应该失败还是重新入队，统一由本对象判断，避免规则散落在各处。
 *
 * 纯函数、不依赖 Android：JVM 测试可以直接覆盖。
 */
internal object TransferRecoveryManager {
    /** 重试一个发送任务时的动作。 */
    enum class RetryAction {
        REQUEUE,
        FAIL_SOURCE_MISSING,
        FAIL_NOT_PREPARED,
        IGNORE,
    }

    /**
     * 可删除的任务状态：完成、失败或取消。进行中/可续传任务必须先取消，
     * 避免删除记录后后台会话继续写同名临时文件。
     */
    fun canDelete(state: TaskState): Boolean =
        state == TaskState.COMPLETED || state == TaskState.FAILED || state == TaskState.CANCELLED

    /** 有资格自动续传的发送任务：已排队或已中断，且方向为发送。 */
    fun resumableSends(tasks: List<TransferTask>): List<TransferTask> = tasks.filter {
        it.direction == TaskDirection.SEND &&
            (it.state == TaskState.QUEUED || it.state == TaskState.INTERRUPTED)
    }

    /**
     * 重试语义必须与旧版一致：
     * - 已完成/已取消/正在传输/等确认的任务不在这里处理；
     * - 源文件不存在 → 失败；
     * - 上次准备没写完（sha 不是 64 位或 size 为负）→ 要求用户重新选择文件；
     * - 其余重新入队，续传偏移由接收端 ACK 重新协商。
     */
    fun retryAction(task: TransferTask, sourceAvailable: Boolean): RetryAction {
        if (task.direction != TaskDirection.SEND) return RetryAction.IGNORE
        return when {
            !sourceAvailable || task.localPath == null -> RetryAction.FAIL_SOURCE_MISSING
            task.sha256.length != 64 || task.size < 0 -> RetryAction.FAIL_NOT_PREPARED
            else -> RetryAction.REQUEUE
        }
    }
}
