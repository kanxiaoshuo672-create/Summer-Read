package com.dsh.srbt.transfer

import com.dsh.srbt.link.PeerConnection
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
    fun updateTask(id: String, block: (TransferTask) -> TransferTask): TransferTask?
    fun acquireWakeLock()
    fun releaseWakeIfIdle()
    fun deleteSendCache(task: TransferTask)
}
