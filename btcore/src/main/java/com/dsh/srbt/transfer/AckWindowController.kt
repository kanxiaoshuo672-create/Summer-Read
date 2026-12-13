package com.dsh.srbt.transfer

import com.dsh.srbt.model.AckMessage
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.FileAccept
/**
 * 发送窗口与累计 ACK 的纯规则。
 *
 * - ACK 只允许前进，重复/回退 ACK 不会把 confirmedOffset 拉回去；
 * - offset 超过文件大小时截断到 size；
 * - 窗口由接收端在 ACCEPT/ACK 中声明，至少按 1 计算；
 * - 重传范围永远是 [ackedOffset, nextOffset)，不会重发已确认字节。
 *
 * 阻塞等待仍在发送 worker 里完成，这里只负责“是否可发/是否超时/发多少”的判定，
 * 因此可以独立做 JVM 测试。
 */
internal class AckWindowController {
    fun chunksInFlight(session: SendSession): Int =
        TransferChunkPolicy.chunksInFlight(session.nextOffset, session.ackedOffset, session.chunkSize)

    fun canSend(session: SendSession): Boolean =
        chunksInFlight(session) < session.window.coerceAtLeast(1)

    fun applyAck(session: SendSession, ack: AckMessage): Long? = synchronized(session.lock) {
        if (ack.offset <= session.ackedOffset) return null
        session.ackedOffset = minOf(ack.offset, session.size)
        session.lastAckAt = System.currentTimeMillis()
        session.window = ack.window.coerceAtLeast(0)
        session.lock.notifyAll()
        session.ackedOffset
    }

    fun applyAccept(session: SendSession, accept: FileAccept) {
        synchronized(session.lock) {
            if (accept.offset > session.size) return
            session.accept = accept
            session.window = accept.window
            session.lock.notifyAll()
        }
    }

    fun timedOut(session: SendSession, now: Long = System.currentTimeMillis()): Boolean =
        now - session.lastAckAt >= BtConstants.ACK_TIMEOUT_MS

    fun remainingTimeout(session: SendSession, now: Long = System.currentTimeMillis()): Long =
        (BtConstants.ACK_TIMEOUT_MS - (now - session.lastAckAt)).coerceAtLeast(1L)

    fun markAckDeadline(session: SendSession) {
        synchronized(session.lock) { session.lastAckAt = System.currentTimeMillis() }
    }

    /** 重传范围；空范围返回 null。 */
    fun resendRange(session: SendSession): LongRange? {
        val start = session.ackedOffset
        val end = session.nextOffset
        return if (end > start) start until end else null
    }
}
