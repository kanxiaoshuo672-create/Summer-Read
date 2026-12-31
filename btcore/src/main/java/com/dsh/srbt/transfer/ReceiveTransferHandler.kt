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
    private sealed class DoneOutcome {
        class Failed(val actual: String?) : DoneOutcome()
        class Published(val actual: String, val result: FileTransferManager.PublishResult) : DoneOutcome()
        object Error : DoneOutcome()
    }

    fun acceptOffer(taskId: String, accept: Boolean, rejectReason: String = "接收方拒绝") {
        val task = host.store.findReceive(taskId) ?: return
        if (!accept) {
            if (task.state == TaskState.WAITING_ACCEPT) {
                host.updateTask(
                    taskId,
                    reason = TransferReasonCode.LOCAL_CANCEL,
                    expected = setOf(TaskState.WAITING_ACCEPT),
                ) {
                    it.copy(state = TaskState.CANCELLED, error = rejectReason)
                }
            }
            host.sendControl(task, MessageType.REJECT, Messages.encodeReject(taskId, rejectReason))
            return
        }
        if (!TransferAcceptPolicy.canAccept(task, host.connection()?.peer?.deviceId)) {
            // 任务来自旧的连接/旧设备，或已不在等待确认状态；绝不能把当前连接当作
            // 原发送方并据此发出 ACCEPT。
            host.sendControl(task, MessageType.REJECT, Messages.encodeReject(taskId, "任务与当前连接不匹配"))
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
            val updated = host.updateTask(
                taskId,
                expected = setOf(TaskState.WAITING_ACCEPT),
            ) {
                it.copy(
                    state = TaskState.TRANSFERRING,
                    confirmedOffset = prepared.offset,
                    localPath = prepared.file.absolutePath,
                    error = null,
                    reasonCode = null,
                    startedAt = System.currentTimeMillis(),
                )
            }
            if (updated == null || updated.state != TaskState.TRANSFERRING) {
                // 准备期间任务已被取消/暂停：关闭刚打开的通道，不发送 ACCEPT。
                host.sessions.removeReceive(taskId)
                closeSession(session)
                host.releaseWakeIfIdle()
                return
            }
            val ok = host.sendControl(
                task,
                MessageType.ACCEPT,
                Messages.encodeAccept(
                    FileAccept(taskId, prepared.offset, task.chunkSize, BtConstants.WINDOW_CHUNKS),
                ),
            )
            if (!ok) {
                host.sessions.removeReceive(taskId)
                closeSession(session)
                host.updateTask(taskId, reason = TransferReasonCode.LINK_DISCONNECTED) {
                    it.copy(state = TaskState.INTERRUPTED, error = "连接已断开")
                }
                host.releaseWakeIfIdle()
            }
        } catch (error: Exception) {
            host.updateTask(
                taskId,
                reason = TransferReasonCode.STORAGE_IO_ERROR,
                exceptionCategory = error.javaClass.simpleName,
                expected = setOf(TaskState.WAITING_ACCEPT),
            ) {
                it.copy(state = TaskState.FAILED, error = "无法创建临时文件")
            }
            host.sendControl(task, MessageType.REJECT, Messages.encodeReject(taskId, "接收端无法写入文件"))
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
                host.sendControl(
                    existing,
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
                host.updateTask(offer.taskId, reason = TransferReasonCode.STORAGE_IO_ERROR) {
                    it.copy(state = TaskState.FAILED, error = "存储空间不足")
                }
            }
            conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "接收端存储空间不足"))
            return
        }
        val registered: TransferTask = if (existing == null) {
            if (!host.store.admitReceive(task, BtConstants.MAX_PENDING_RECEIVE_TASKS)) {
                conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "待处理接收任务过多"))
                return
            }
            task
        } else {
            // 条件更新防止 OFFER 与本地取消/完成并发时把已决定的任务重新改成等待确认。
            host.updateTask(
                existing.id,
                expected = setOf(TaskState.INTERRUPTED, TaskState.PAUSED, TaskState.FAILED),
            ) {
                it.copy(state = TaskState.WAITING_ACCEPT, error = null)
            } ?: run {
                conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "任务状态已变化"))
                return
            }
        }
        host.listener.onOffer(registered)
        // 未确认/旧版对端不能自动接收；只有用户显式接受后才提升为可信设备。
        if (TransferAcceptPolicy.canAutoAccept(conn.trusted, autoAccept(), resumable)) {
            acceptOffer(registered.id, true)
        } else {
            offerTimer.schedule({
                val latest = host.store.get(registered.id) ?: return@schedule
                if (latest.state == TaskState.WAITING_ACCEPT) {
                    host.updateTask(
                        registered.id,
                        reason = TransferReasonCode.OFFER_TIMEOUT,
                        expected = setOf(TaskState.WAITING_ACCEPT),
                    ) {
                        it.copy(state = TaskState.INTERRUPTED, error = "等待确认超时")
                    }
                }
            }, 70L, TimeUnit.SECONDS)
        }
    }

    fun onChunk(chunk: ChunkPayload) {
        val session = host.sessions.receive(chunk.taskId) ?: return
        val task = host.store.get(chunk.taskId) ?: return
        var ackNow = false
        var persistOffset = false
        var failure: String? = null
        synchronized(session.lock) {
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
                    failure = "数据包越界"
                    return@synchronized
                }
                TransferChunkPolicy.Decision.ACK_ONLY -> {
                    ackNow = true
                    return@synchronized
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
                    ackNow = true
                    persistOffset = true
                }
            } catch (error: IOException) {
                failure = "写入失败：${error.message ?: "存储空间不足"}"
            }
        }
        failure?.let {
            failReceive(session, it)
            return
        }
        if (!ackNow) return
        if (persistOffset) {
            // Persist the durable offset before telling the sender it is safe.
            val offset = synchronized(session.lock) { session.offset }
            host.updateTask(
                task.id,
                expected = setOf(TaskState.TRANSFERRING, TaskState.WAITING_ACCEPT),
            ) {
                it.copy(state = TaskState.TRANSFERRING, confirmedOffset = offset)
            }
        }
        sendAck(session)
    }

    fun onDone(payload: ByteArray) {
        val (taskId, sha) = Messages.parseDone(payload)
        val session = host.sessions.receive(taskId) ?: return
        val task = host.store.get(taskId) ?: return
        var outcome: DoneOutcome? = null
        var sendAckAgain = false
        synchronized(session.lock) {
            if (session.closed) return
            if (session.offset != task.size) {
                sendAckAgain = true
            } else {
                session.closed = true
                runCatching { session.channel.close() }
                outcome = try {
                    val actual = publisher.sha256(session.temp)
                    if (!actual.equals(sha, ignoreCase = true) || !actual.equals(task.sha256, ignoreCase = true)) {
                        publisher.discard(session.temp)
                        DoneOutcome.Failed(actual)
                    } else {
                        DoneOutcome.Published(actual, publisher.publish(task, session.temp))
                    }
                } catch (_: Exception) {
                    DoneOutcome.Error
                }
            }
        }
        if (sendAckAgain) {
            sendAck(session)
            return
        }
        val result = outcome ?: return
        host.sessions.removeReceive(taskId)
        host.releaseWakeIfIdle()
        when (result) {
            is DoneOutcome.Failed -> {
                host.updateTask(taskId, reason = TransferReasonCode.VERIFY_FAILED) {
                    it.copy(state = TaskState.FAILED, confirmedOffset = 0L, error = "SHA-256 校验失败，请重试")
                }
                host.sendControl(
                    task,
                    MessageType.VERIFIED,
                    Messages.encodeVerified(VerifiedMessage(taskId, false, null, result.actual, "文件校验失败")),
                )
                host.listener.onNotice("文件校验失败：${task.fileName}")
            }
            is DoneOutcome.Published -> {
                if (!result.result.ok) {
                    host.updateTask(taskId, reason = TransferReasonCode.STORAGE_IO_ERROR) {
                        it.copy(state = TaskState.FAILED, error = result.result.reason ?: "保存失败")
                    }
                    host.sendControl(
                        task,
                        MessageType.VERIFIED,
                        Messages.encodeVerified(
                            VerifiedMessage(taskId, false, null, result.actual, result.result.reason),
                        ),
                    )
                } else {
                    val completed = host.updateTask(
                        taskId,
                        evidence = TaskStateRules.Evidence.VERIFIED_SUCCESS,
                    ) {
                        it.copy(
                            state = TaskState.COMPLETED,
                            confirmedOffset = task.size,
                            savedName = result.result.savedName ?: task.fileName,
                            localPath = null,
                            error = null,
                            reasonCode = null,
                        )
                    }
                    host.sendControl(
                        task,
                        MessageType.VERIFIED,
                        Messages.encodeVerified(
                            VerifiedMessage(
                                taskId,
                                true,
                                result.result.savedName ?: task.fileName,
                                result.actual,
                                null,
                            ),
                        ),
                    )
                    if (completed?.state == TaskState.COMPLETED) {
                        host.listener.onTransferCompleted(completed)
                    }
                }
            }
            DoneOutcome.Error -> {
                host.updateTask(taskId, reason = TransferReasonCode.STORAGE_IO_ERROR) {
                    it.copy(state = TaskState.FAILED, error = "校验或保存失败")
                }
                host.sendControl(
                    task,
                    MessageType.VERIFIED,
                    Messages.encodeVerified(VerifiedMessage(taskId, false, null, null, "校验或保存失败")),
                )
            }
        }
        host.releaseWakeIfIdle()
    }

    fun onPeerCancel(taskId: String, reason: String) {
        host.sessions.send(taskId)?.let { session ->
            synchronized(session.lock) {
                session.cancelled = true
                session.lock.notifyAll()
            }
        }
        val receive = host.sessions.receive(taskId)
        if (receive != null) {
            var close = false
            synchronized(receive.lock) {
                if (!receive.closed) {
                    receive.closed = true
                    runCatching { receive.channel.close() }
                    close = true
                }
            }
            host.sessions.removeReceive(taskId)
            if (close) runCatching { receive.temp.delete() }
        }
        host.releaseWakeIfIdle()
        host.updateTask(taskId, reason = TransferReasonCode.PEER_CANCEL) {
            it.copy(state = TaskState.CANCELLED, error = reason)
        }
    }

    fun onPeerPause(taskId: String, reason: String) {
        host.sessions.send(taskId)?.let { session ->
            synchronized(session.lock) {
                session.paused = true
                session.lock.notifyAll()
            }
        }
        host.sessions.receive(taskId)?.let { session ->
            synchronized(session.lock) {
                session.closed = true
                runCatching { session.channel.close() }
            }
            host.sessions.removeReceive(taskId)
        }
        host.updateTask(taskId, reason = TransferReasonCode.PEER_PAUSE) {
            it.copy(state = TaskState.PAUSED, error = reason)
        }
        host.releaseWakeIfIdle()
        host.listener.onNotice("对方暂停了传输")
    }

    private fun sendAck(session: ReceiveSession) {
        val task = host.store.get(session.taskId) ?: return
        host.sendControl(
            task,
            MessageType.ACK,
            Messages.encodeAck(
                AckMessage(session.taskId, session.expectedSeq, session.offset, BtConstants.WINDOW_CHUNKS),
            ),
        )
    }

    private fun failReceive(session: ReceiveSession, reason: String) {
        var close = false
        synchronized(session.lock) {
            if (!session.closed) {
                session.closed = true
                runCatching { session.channel.close() }
                close = true
            }
        }
        if (!close) return
        host.sessions.removeReceive(session.taskId)
        val conn = host.connection()
        val disconnected = conn == null || !conn.isOpen
        host.updateTask(
            session.taskId,
            reason = if (disconnected) TransferReasonCode.LINK_DISCONNECTED else TransferReasonCode.RECEIVE_IO_ERROR,
        ) {
            it.copy(
                state = if (disconnected) TaskState.INTERRUPTED else TaskState.FAILED,
                error = if (disconnected) "连接中断，可继续" else reason,
            )
        }
        host.releaseWakeIfIdle()
        if (!disconnected) {
            val task = host.store.get(session.taskId)
            if (task != null) {
                host.sendControl(task, MessageType.CANCEL, Messages.encodeCancel(session.taskId, reason))
            }
            host.listener.onNotice("接收失败：$reason")
        }
    }

    private fun closeSession(session: ReceiveSession) {
        synchronized(session.lock) {
            session.closed = true
            runCatching { session.channel.close() }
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
