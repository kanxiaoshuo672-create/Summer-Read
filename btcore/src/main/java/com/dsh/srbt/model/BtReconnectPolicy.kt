package com.dsh.srbt.model

/**
 * 自动重连的纯策略判断。
 *
 * 把“哪些未完成任务值得重连、何时不能重连”从 BtEngine 的线程和调度代码中
 * 分离出来，手机端与手表端共用同一规则。手动断开、蓝牙关闭、已到重试上限时
 * 都不再自动连接，避免重复连接和无限重试。
 */
object BtReconnectPolicy {
    private val RESUMABLE = setOf(TaskState.INTERRUPTED, TaskState.QUEUED, TaskState.WAITING_ACCEPT)
    private val RECONNECTABLE = RESUMABLE + TaskState.TRANSFERRING

    fun shouldResumeOnStart(tasks: List<TransferTask>): Boolean = tasks.any { it.state in RESUMABLE }

    fun shouldReconnect(
        manualDisconnect: Boolean,
        lastPeerAddress: String?,
        tasks: List<TransferTask>,
        attempts: Int,
    ): Boolean {
        if (manualDisconnect || lastPeerAddress.isNullOrBlank()) return false
        if (attempts >= BtConstants.RECONNECT_ATTEMPTS) return false
        return tasks.any { it.state in RECONNECTABLE }
    }
}
