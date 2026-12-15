package com.dsh.srbt.transfer

import com.dsh.srbt.model.AckMessage
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.ChunkPayload
import com.dsh.srbt.model.FileAccept
import com.dsh.srbt.model.FileOffer
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.ResumePolicy
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferAcceptPolicy
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.model.VerifiedMessage
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 接收侧：OFFER 校验与确认、CHUNK 落盘/ACK、DONE 校验与发布、取消/暂停处理。
 *
 * 临时文件、SHA 与发布由 [TransferFilePublisher] 负责；会话由
 * [TransferSessionRegistry] 持有。协议字段、ACK 语义与 9.3.0 完全一致。
 */
internal class ReceiveTransferHandler(
    private val host: TransferHost,
    private val publisher: TransferFilePublisher,
    private val offerTimer: ScheduledExecutorService,
    private val freeBytes: () -> Long,
    private val sizeLimit: () -> (String) -> Long,
    private val autoAccept: () -> Boolean,
) {
    fun acceptOffer(taskId: String, accept: Boolean, rejectReason: String = "接收方拒绝") {
        val task = host.store.findReceive(taskId) ?: return
        if (!accept) {
            host.updateTask(taskId) { it.copy(state = TaskState.CANCELLED, error = rejectReason) }
            host.connection()?.send(MessageType.REJECT, Messages.encodeReject(taskId, rejectReason))
            return
        }
        if (!TransferAcceptPolicy.canAccept(task, host.connection()?.peer?.deviceId)) {
            // 任务来自旧的连接/旧设备，或已不在等待确认状态；绝不能把当前连接当作
            // 原发送方并据此发出 ACCEPT。
            host.connection()?.send(MessageType.REJECT, Messages.encodeReject(taskId, "任务与当前连接不匹配"))
            return
        }
        val temp = task.localPath?.let(::File) ?: host.store.tempFile(taskId)
        try {
            val prepared = publisher.prepare(task, temp)
            val session = ReceiveSession(
                taskId,
                prepared.file,
                prepared.channel,
                prepared.offset,
                (prepared.offset / task.chunkSize).toInt(),
            )
            host.sessions.putReceive(session)
            host.acquireWakeLock()
            host.updateTask(taskId) {
                it.copy(
                    state = TaskState.TRANSFERRING,
                    confirmedOffset = prepared.offset,
                    localPath = prepared.file.absolutePath,
                    error = null,
                    startedAt = System.currentTimeMillis(),
                )
            }
            val ok = host.connection()?.send(
                MessageType.ACCEPT,
                Messages.encodeAccept(
                    FileAccept(taskId, prepared.offset, task.chunkSize, BtConstants.WINDOW_CHUNKS),
                ),
            ) ?: false
            if (!ok) {
                host.sessions.removeReceive(taskId)
                runCatching { prepared.channel.close() }
                host.updateTask(taskId) { it.copy(state = TaskState.INTERRUPTED) }
            }
        } catch (error: Exception) {
            host.updateTask(taskId) { it.copy(state = TaskState.FAILED, error = "无法创建临时文件") }
            host.connection()?.send(MessageType.REJECT, Messages.encodeReject(taskId, "接收端无法写入文件"))
        }
    }

    fun onOffer(offer: FileOffer) {
        val conn = host.connection() ?: return
        val safeName = BtUtil.sanitizeTransferFileName(offer.fileName)
        if (safeName == null) {
            conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "不支持的文件类型"))
            return
        }
        val existing = host.store.findReceive(offer.taskId)
        if (existing != null) {
            if (existing.peerId != conn.peer.deviceId) {
                conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "任务属于其他设备"))
                return
            }
            if (existing.direction != TaskDirection.RECEIVE ||
                !ResumePolicy.sameFingerprint(existing.sha256, existing.size, offer.sha256, offer.size)
            ) {
                conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "任务指纹不一致"))
                return
            }
            if (existing.state == TaskState.COMPLETED) {
                conn.send(
                    MessageType.VERIFIED,
                    Messages.encodeVerified(
                        VerifiedMessage(offer.taskId, true, existing.savedName, existing.sha256, null),
                    ),
                )
                return
            }
            if (existing.state == TaskState.CANCELLED) {
                conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "任务已取消"))
                return
            }
            // 重复 OFFER 不应重新通知或再挂一个 70 秒定时器；对未知/未确认设备来说，
            // 同一 taskId 的报价洪泛也必须是无副作用的。
            if (existing.state == TaskState.WAITING_ACCEPT || existing.state == TaskState.TRANSFERRING) {
                return
            }
        }
        val limit = sizeLimit()(safeName)
        if (offer.size > limit) {
            conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "超过该格式的大小上限"))
            return
        }
        val resumable = existing != null && existing.state != TaskState.FAILED
        val base = existing ?: TransferTask(
            id = offer.taskId,
            direction = TaskDirection.RECEIVE,
            peerId = conn.peer.deviceId,
            peerName = conn.peer.name,
            fileName = safeName,
            size = offer.size,
            sha256 = offer.sha256,
            chunkSize = offer.chunkSize,
            mime = offer.mime,
            state = TaskState.WAITING_ACCEPT,
            localPath = host.store.tempFile(offer.taskId).absolutePath,
        )
        val task = if (existing == null) base else base.copy(state = TaskState.WAITING_ACCEPT, error = null)
        val free = freeBytes()
        val need = (offer.size - task.confirmedOffset).coerceAtLeast(0)
        if (free in 1 until need + BtConstants.MIN_FREE_SPACE_MARGIN) {
            if (existing != null) {
                host.store.upsert(task.copy(state = TaskState.FAILED, error = "存储空间不足"))
            }
            conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "接收端存储空间不足"))
            return
        }
        if (existing == null) {
            if (!host.store.admitReceive(task, BtConstants.MAX_PENDING_RECEIVE_TASKS)) {
                conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "待处理接收任务过多"))
                return
            }
        } else {
            host.store.upsert(task)
        }
        host.listener.onOffer(task)
        // 未确认/旧版对端不能自动接收；只有用户显式接受后才提升为可信设备。
        if (TransferAcceptPolicy.canAutoAccept(conn.trusted, autoAccept(), resumable)) {
            acceptOffer(task.id, true)
        } else {
            offerTimer.schedule({
                val latest = host.store.get(task.id) ?: return@schedule
                if (latest.state == TaskState.WAITING_ACCEPT) {
                    host.updateTask(task.id) { it.copy(state = TaskState.INTERRUPTED, error = "等待确认超时") }
                }
            }, 70L, TimeUnit.SECONDS)
        }
    }

    fun onChunk(chunk: ChunkPayload) {
        val session = host.sessions.receive(chunk.taskId) ?: return
        val task = host.store.get(chunk.taskId) ?: return
        if (session.closed) return
        when (TransferChunkPolicy.decide(
            seq = chunk.seq,
            offset = chunk.offset,
            dataSize = chunk.data.size,
            taskSize = task.size,
            chunkSize = task.chunkSize,
            expectedSeq = session.expectedSeq,
            sessionOffset = session.offset,
        )) {
            TransferChunkPolicy.Decision.REJECT -> {
                failReceive(session, "数据包越界")
                return
            }
            TransferChunkPolicy.Decision.ACK_ONLY -> {
                sendAck(session)
                return
            }
            TransferChunkPolicy.Decision.APPLY -> Unit
        }
        try {
            writeFully(session.channel, chunk.data, session.offset)
            session.channel.force(false)
            session.offset += chunk.data.size
            session.expectedSeq++
            val done = session.offset >= task.size
            if (session.expectedSeq % BtConstants.ACK_EVERY_CHUNKS == 0 || done) {
                // Persist the durable offset before telling the sender it is safe.
                host.updateTask(task.id) {
                    it.copy(state = TaskState.TRANSFERRING, confirmedOffset = session.offset)
                }
                sendAck(session)
            }
        } catch (error: IOException) {
            failReceive(session, "写入失败：${error.message ?: "存储空间不足"}")
        }
    }

    fun onDone(payload: ByteArray) {
        val (taskId, sha) = Messages.parseDone(payload)
        val session = host.sessions.receive(taskId) ?: return
        val task = host.store.get(taskId) ?: return
        if (session.offset != task.size) {
            sendAck(session)
            return
        }
        runCatching { session.channel.close() }
        host.sessions.removeReceive(taskId)
        host.releaseWakeIfIdle()
        try {
            val actual = publisher.sha256(session.temp)
            if (!actual.equals(sha, ignoreCase = true) || !actual.equals(task.sha256, ignoreCase = true)) {
                publisher.discard(session.temp)
                host.updateTask(taskId) {
                    it.copy(state = TaskState.FAILED, confirmedOffset = 0L, error = "SHA-256 校验失败，请重试")
                }
                host.connection()?.send(
                    MessageType.VERIFIED,
                    Messages.encodeVerified(VerifiedMessage(taskId, false, null, actual, "文件校验失败")),
                )
                host.listener.onNotice("文件校验失败：${task.fileName}")
                host.releaseWakeIfIdle()
                return
            }
            val result = publisher.publish(task, session.temp)
            if (!result.ok) {
                host.updateTask(taskId) { it.copy(state = TaskState.FAILED, error = result.reason ?: "保存失败") }
                host.connection()?.send(
                    MessageType.VERIFIED,
                    Messages.encodeVerified(VerifiedMessage(taskId, false, null, actual, result.reason)),
                )
                host.releaseWakeIfIdle()
                return
            }
            val completed = host.updateTask(taskId) {
                it.copy(
                    state = TaskState.COMPLETED,
                    confirmedOffset = task.size,
                    savedName = result.savedName ?: task.fileName,
                    localPath = null,
                )
            }
            host.connection()?.send(
                MessageType.VERIFIED,
                Messages.encodeVerified(
                    VerifiedMessage(taskId, true, result.savedName ?: task.fileName, actual, null),
                ),
            )
            completed?.let { host.listener.onTransferCompleted(it) }
            host.releaseWakeIfIdle()
        } catch (error: Exception) {
            host.updateTask(taskId) { it.copy(state = TaskState.FAILED, error = "校验或保存失败") }
            host.connection()?.send(
                MessageType.VERIFIED,
                Messages.encodeVerified(VerifiedMessage(taskId, false, null, null, "校验或保存失败")),
            )
            host.releaseWakeIfIdle()
        }
    }

    fun onPeerCancel(taskId: String, reason: String) {
        host.sessions.send(taskId)?.let { synchronized(it.lock) { it.cancelled = true; it.lock.notifyAll() } }
        host.sessions.removeReceive(taskId)?.let {
            runCatching { it.channel.close() }
            it.temp.delete()
        }
        host.releaseWakeIfIdle()
        host.updateTask(taskId) {
            if (it.state == TaskState.COMPLETED) it else it.copy(state = TaskState.CANCELLED, error = reason)
        }
    }

    fun onPeerPause(taskId: String, reason: String) {
        host.sessions.send(taskId)?.let { synchronized(it.lock) { it.paused = true; it.lock.notifyAll() } }
        host.sessions.removeReceive(taskId)?.let { runCatching { it.channel.close() } }
        host.updateTask(taskId) { task ->
            if (task.state == TaskState.COMPLETED) task else task.copy(state = TaskState.PAUSED, error = reason)
        }
        host.releaseWakeIfIdle()
        host.listener.onNotice("对方暂停了传输")
    }

    private fun sendAck(session: ReceiveSession) {
        host.connection()?.send(
            MessageType.ACK,
            Messages.encodeAck(
                AckMessage(session.taskId, session.expectedSeq, session.offset, BtConstants.WINDOW_CHUNKS),
            ),
        )
    }

    private fun failReceive(session: ReceiveSession, reason: String) {
        if (session.closed) return
        session.closed = true
        runCatching { session.channel.close() }
        host.sessions.removeReceive(session.taskId)
        val conn = host.connection()
        val disconnected = conn == null || !conn.isOpen
        host.updateTask(session.taskId) {
            it.copy(
                state = if (disconnected) TaskState.INTERRUPTED else TaskState.FAILED,
                error = if (disconnected) "连接中断，可继续" else reason,
            )
        }
        host.releaseWakeIfIdle()
        if (!disconnected) {
            conn?.send(MessageType.CANCEL, Messages.encodeCancel(session.taskId, reason))
            host.listener.onNotice("接收失败：$reason")
        }
    }

    private fun writeFully(channel: FileChannel, data: ByteArray, position: Long) {
        val buffer = ByteBuffer.wrap(data)
        var offset = position
        while (buffer.hasRemaining()) {
            val written = channel.write(buffer, offset)
            if (written <= 0) throw IOException("磁盘写入返回 0")
            offset += written
        }
    }
}
