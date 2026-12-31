package com.dsh.srbt.transfer

import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState

/**
 * 一次任务状态变化的结构化诊断事件。
 *
 * 事件只包含受控元数据，不包含文件正文、完整路径、配对密钥、认证 Token 或协议载荷。
 * 由 [FileTransferManager] 在状态变化时创建，并通过 [com.dsh.srbt.BtEngine.Listener]
 * 的默认空实现回调交给 FSC 等观察方。
 */
data class TransferDiagnosticEvent(
    val taskId: String,
    val direction: TaskDirection,
    val state: TaskState,
    val previousState: TaskState?,
    val channel: String?,
    /** 墙钟时间，仅用于展示/排序；耗时计算一律使用单调时钟。 */
    val occurredAt: Long,
    val confirmedOffset: Long,
    val size: Long,
    val exceptionCategory: String?,
    val reasonCode: TransferReasonCode?,
    /** 连接代数值或传输尝试标识，用于区分旧连接回调。 */
    val attemptId: String?,
    /** FSC 测试运行的独立标识；未开始诊断运行时为 null。 */
    val runId: String?,
    /** 本次传输尝试实际耗时；等待用户确认的时间不计入。未测量时为 null，不能用 0 代替。 */
    val attemptElapsedMs: Long?,
    /** 同一任务累计实际传输耗时（跨续传尝试）；尚未测量时为 null。 */
    val totalElapsedMs: Long?,
    val startedAt: Long,
    val finishedAt: Long,
) {
    val terminal: Boolean
        get() = state == TaskState.COMPLETED || state == TaskState.FAILED || state == TaskState.CANCELLED
}
