package com.dsh.srbt.transfer

import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
/**
 * 传输协调器向发送 worker / 接收 handler 暴露的最小能力。
 *
 * 不暴露 manager 的字段，避免子组件反过来操作整个门面；所有任务状态写入都经过
 * [updateTask]，从而统一持久化和监听器通知。
 */
internal interface TransferHost {
    val store: TaskStore
    val listener: FileTransferManager.Listener
    val sessions: TransferSessionRegistry
    val ack: AckWindowController

    fun connection(): PeerConnection?

    /** 仅当任务属于当前连接时发送控制帧，避免旧任务向新连接发送 ACK/CANCEL/PAUSE。 */
    fun sendControl(task: TransferTask, type: Int, payload: ByteArray): Boolean

    /**
     * 统一的受控任务写入入口。状态迁移由 [TaskStore] 按 [TaskStateRules] 校验；
     * [evidence] 只在“完成证据”与取消竞态时使用，[reason] 写入本地原因代码。
     */
    fun updateTask(
        id: String,
        evidence: TaskStateRules.Evidence = TaskStateRules.Evidence.NONE,
        reason: TransferReasonCode? = null,
        exceptionCategory: String? = null,
        expected: Set<TaskState>? = null,
        block: (TransferTask) -> TransferTask,
    ): TransferTask?

    fun acquireWakeLock()
    fun releaseWakeIfIdle()
    fun deleteSendCache(task: TransferTask)
}
