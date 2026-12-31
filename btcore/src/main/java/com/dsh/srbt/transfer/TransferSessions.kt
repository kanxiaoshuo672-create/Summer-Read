package com.dsh.srbt.transfer

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.FileAccept
import com.dsh.srbt.model.VerifiedMessage
import java.io.File
import java.nio.channels.FileChannel

/**
 * 一次发送/接收会话的内存状态。
 *
 * 只保存计数器与同步点，不持有文件句柄或连接；生命周期由 FileTransferManager
 * 的 sendSessions/receiveSessions 拥有。
 */
internal class SendSession(val taskId: String, val size: Long, val chunkSize: Int) {
    val lock = java.lang.Object()

    @Volatile var ackedOffset = 0L
    @Volatile var nextOffset = 0L
    @Volatile var window = BtConstants.WINDOW_CHUNKS
    @Volatile var lastAckAt = System.currentTimeMillis()
    @Volatile var cancelled = false
    @Volatile var paused = false
    var accept: FileAccept? = null
    var rejected: String? = null
    var verified: VerifiedMessage? = null
}

internal class ReceiveSession(
    val taskId: String,
    val temp: File,
    val channel: FileChannel,
    var offset: Long,
    var expectedSeq: Int,
) {
    /** 保护写入/关闭/删除临时文件不互相覆盖。 */
    val lock = java.lang.Object()

    @Volatile var closed = false
}
