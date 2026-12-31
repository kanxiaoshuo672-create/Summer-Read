package com.dsh.srbt.transfer

import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.FileAccept
import com.dsh.srbt.model.FileOffer
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.ResumePolicy
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.model.VerifiedMessage
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue

/**
 * 发送任务执行器：排队、OFFER/ACCEPT、分块发送、窗口等待、ACK 超时重传、VERIFIED 收尾。
 *
 * 只使用 [TransferHost] 暴露的能力；会话状态仍由 [TransferSessionRegistry] 持有，
 * ACK 规则由 [AckWindowController] 判定。传输协议、帧字段和 UUID 均未改变。
 */
internal class SendTransferWorker(private val host: TransferHost) {
    private val queue = LinkedBlockingQueue<String>()
    private val queuedIds = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var running = true

    private val thread = Thread({ sendLoop() }, "srbt-send").apply { isDaemon = true }

    fun start() {
        thread.start()
    }

    fun enqueue(taskId: String) {
        if (queuedIds.add(taskId)) queue.offer(taskId)
    }

    fun forget(taskId: String) {
        queuedIds.remove(taskId)
    }

    fun shutdown() {
        running = false
        thread.interrupt()
        queue.clear()
        queuedIds.clear()
    }

    private fun sendLoop() {
        while (running) {
            val id = try {
                queue.take()
            } catch (_: InterruptedException) {
                return
            }
            queuedIds.remove(id)
            val task = host.store.get(id) ?: continue
            if (task.state != TaskState.QUEUED && task.state != TaskState.INTERRUPTED) continue
            val conn = host.connection() ?: run {
                host.updateTask(id, reason = TransferReasonCode.LINK_DISCONNECTED) {
                    it.copy(state = TaskState.INTERRUPTED, error = "连接已断开")
                }
                continue
            }
            try {
                sendOne(task, conn)
            } catch (_: TaskCancelled) {
                host.updateTask(id) { it.copy(state = TaskState.CANCELLED) }
            } catch (_: TaskPaused) {
                host.updateTask(id) { it.copy(state = TaskState.PAUSED) }
            } catch (error: TaskRejected) {
                host.updateTask(id, reason = TransferReasonCode.PEER_REJECTED) {
                    it.copy(state = TaskState.FAILED, error = error.message)
                }
            } catch (error: Exception) {
                val reason = (error as? TransferFailure)?.reasonCode ?: failureCode(error)
                host.updateTask(
                    id,
                    reason = reason,
                    exceptionCategory = error.javaClass.simpleName,
                ) {
                    it.copy(
                        state = TaskState.INTERRUPTED,
                        error = error.message ?: "传输中断",
                    )
                }
            }
        }
    }

    private fun failureCode(error: Exception): TransferReasonCode = when {
        error is java.io.EOFException -> TransferReasonCode.LINK_DISCONNECTED
        error is IOException && error.message?.contains("连接") == true -> TransferReasonCode.LINK_DISCONNECTED
        error is IOException -> TransferReasonCode.STORAGE_IO_ERROR
        else -> TransferReasonCode.UNKNOWN
    }

    private fun sendOne(task: TransferTask, conn: PeerConnection) {
        val source = task.localPath?.let(::File)
        if (source == null || !source.isFile) {
            host.updateTask(task.id, reason = TransferReasonCode.SOURCE_UNAVAILABLE) {
                it.copy(state = TaskState.FAILED, error = "源文件已不可用")
            }
            return
        }
        if (task.sha256.length != 64 || task.size < 0) {
            host.updateTask(task.id, reason = TransferReasonCode.PREPARE_FAILED) {
                it.copy(state = TaskState.FAILED, error = "文件准备不完整")
            }
            return
        }
        val session = SendSession(task.id, task.size, task.chunkSize)
        host.sessions.putSend(session)
        host.acquireWakeLock()
        try {
            // 取消与 worker 启动存在窗口：确认任务仍允许发送，取消中的任务绝不能发 OFFER。
            val latest = host.store.get(task.id)
            if (latest?.state == TaskState.CANCELLED) throw TaskCancelled()
            if (latest == null || (latest.state != TaskState.QUEUED && latest.state != TaskState.INTERRUPTED)) {
                return
            }
            host.updateTask(task.id, expected = setOf(TaskState.QUEUED, TaskState.INTERRUPTED)) {
                it.copy(
                    state = TaskState.WAITING_ACCEPT,
                    peerId = conn.peer.deviceId,
                    peerName = conn.peer.name,
                    error = null,
                    reasonCode = null,
                )
            }
            val offered = conn.send(
                MessageType.OFFER,
                Messages.encodeOffer(
                    FileOffer(task.id, task.fileName, task.size, task.sha256, task.chunkSize, task.mime),
                ),
            )
            if (!offered) throw TransferFailure(TransferReasonCode.LINK_DISCONNECTED, "连接已断开")
            val accept = awaitAccept(session, conn)
            session.verified?.let { verified ->
                finishSend(task, verified)
                return
            }
            // The receiver's final resume point may be EOF and not chunk-aligned. Keep EOF as
            // EOF; aligning it down would resend a partial tail the receiver has already got.
            val offset = ResumePolicy.alignResumeOffset(accept.offset, task.size, task.chunkSize)
            session.ackedOffset = offset
            session.nextOffset = offset
            session.window = accept.window
            session.lastAckAt = System.currentTimeMillis()
            host.updateTask(task.id) {
                it.copy(
                    state = TaskState.TRANSFERRING,
                    confirmedOffset = offset,
                    error = null,
                    startedAt = System.currentTimeMillis(),
                )
            }
            streamFile(task, source, conn, session, offset)
            awaitAllAcked(session, conn)
            if (!conn.send(MessageType.DONE, Messages.encodeDone(task.id, task.sha256))) {
                throw TransferFailure(TransferReasonCode.LINK_DISCONNECTED, "连接已断开")
            }
            val verified = awaitVerified(session, conn)
            if (verified?.ok == true) {
                completeSend(task, verified)
            } else {
                host.updateTask(task.id, reason = TransferReasonCode.VERIFY_FAILED) {
                    it.copy(state = TaskState.FAILED, error = verified?.reason ?: "文件校验失败")
                }
            }
        } finally {
            host.sessions.removeSend(task.id)
            host.releaseWakeIfIdle()
            val latest = host.store.get(task.id)
            if (latest != null && (latest.state == TaskState.CANCELLED || latest.state == TaskState.COMPLETED)) {
                host.deleteSendCache(latest)
            }
        }
    }

    private fun streamFile(
        task: TransferTask,
        source: File,
        conn: PeerConnection,
        session: SendSession,
        startOffset: Long,
    ) {
        RandomAccessFile(source, "r").use { input ->
            input.seek(startOffset)
            val buffer = ByteArray(task.chunkSize)
            var seq = (startOffset / task.chunkSize).toInt()
            while (session.nextOffset < task.size) {
                awaitWindow(session, conn)
                val remaining = task.size - session.nextOffset
                val count = minOf(task.chunkSize.toLong(), remaining).toInt()
                input.seek(session.nextOffset)
                input.readFully(buffer, 0, count)
                val data = if (count == buffer.size) buffer.copyOf() else buffer.copyOf(count)
                val sent = conn.send(
                    MessageType.CHUNK,
                    Messages.encodeChunk(task.id, seq, session.nextOffset, data),
                )
                if (!sent) throw TransferFailure(TransferReasonCode.LINK_DISCONNECTED, "连接已断开")
                session.nextOffset += count
                seq++
            }
        }
    }

    private fun awaitWindow(session: SendSession, conn: PeerConnection) {
        var retries = 0
        while (true) {
            checkAbort(session)
            if (!conn.isOpen) throw TransferFailure(TransferReasonCode.LINK_DISCONNECTED, "连接已断开")
            if (host.ack.canSend(session)) return
            val timedOut = synchronized(session.lock) {
                if (host.ack.timedOut(session)) {
                    true
                } else {
                    session.lock.wait(host.ack.remainingTimeout(session))
                    false
                }
            }
            checkAbort(session)
            if (timedOut) {
                retries++
                if (retries > BtConstants.SEND_RETRIES) {
                    throw TransferFailure(TransferReasonCode.ACK_TIMEOUT, "等待接收确认超时")
                }
                resendUnacked(session, conn)
                host.ack.markAckDeadline(session)
            }
        }
    }

    private fun awaitAllAcked(session: SendSession, conn: PeerConnection) {
        var retries = 0
        while (session.ackedOffset < session.size) {
            checkAbort(session)
            if (!conn.isOpen) throw TransferFailure(TransferReasonCode.LINK_DISCONNECTED, "连接已断开")
            val timedOut = synchronized(session.lock) {
                if (host.ack.timedOut(session)) {
                    true
                } else {
                    session.lock.wait(host.ack.remainingTimeout(session))
                    false
                }
            }
            checkAbort(session)
            if (timedOut) {
                retries++
                if (retries > BtConstants.SEND_RETRIES) {
                    throw TransferFailure(TransferReasonCode.ACK_TIMEOUT, "传输确认超时")
                }
                resendUnacked(session, conn)
                host.ack.markAckDeadline(session)
            }
        }
    }

    private fun resendUnacked(session: SendSession, conn: PeerConnection) {
        val path = host.store.get(session.taskId)?.localPath ?: return
        val source = File(path)
        if (!source.isFile) return
        val range = host.ack.resendRange(session) ?: return
        val chunkSize = session.chunkSize
        RandomAccessFile(source, "r").use { input ->
            var offset = range.first
            while (offset < session.nextOffset) {
                val count = minOf(chunkSize.toLong(), session.nextOffset - offset).toInt()
                input.seek(offset)
                val data = ByteArray(count)
                input.readFully(data)
                val seq = (offset / chunkSize).toInt()
                if (!conn.send(MessageType.CHUNK, Messages.encodeChunk(session.taskId, seq, offset, data))) return
                offset += count
            }
        }
    }

    private fun awaitAccept(session: SendSession, conn: PeerConnection): FileAccept {
        val deadline = System.currentTimeMillis() + BtConstants.OFFER_TIMEOUT_MS
        synchronized(session.lock) {
            while (session.accept == null && session.rejected == null && session.verified == null) {
                checkAbort(session)
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) throw TransferFailure(TransferReasonCode.OFFER_TIMEOUT, "对方未确认接收")
                if (!conn.isOpen) throw TransferFailure(TransferReasonCode.LINK_DISCONNECTED, "连接已断开")
                session.lock.wait(minOf(remaining, 500L))
            }
            session.rejected?.let { throw TaskRejected(it) }
            session.verified?.let {
                // The receiver already has this exact file (for example the final VERIFIED frame
                // was lost). Treat the offer as acknowledged instead of waiting for a new ACCEPT.
                return FileAccept(session.taskId, session.size, session.chunkSize, 1)
            }
            return session.accept
                ?: throw TransferFailure(TransferReasonCode.OFFER_TIMEOUT, "对方未确认接收")
        }
    }

    private fun finishSend(task: TransferTask, verified: VerifiedMessage) {
        if (verified.ok) {
            completeSend(task, verified)
        } else {
            host.updateTask(task.id, reason = TransferReasonCode.VERIFY_FAILED) {
                it.copy(state = TaskState.FAILED, error = verified.reason ?: "文件校验失败")
            }
        }
    }

    private fun completeSend(task: TransferTask, verified: VerifiedMessage) {
        val before = host.store.get(task.id)?.state
        host.updateTask(
            task.id,
            evidence = TaskStateRules.Evidence.VERIFIED_SUCCESS,
        ) {
            it.copy(
                state = TaskState.COMPLETED,
                confirmedOffset = task.size,
                savedName = verified.savedName,
                error = null,
                reasonCode = null,
            )
        }
        if (before != TaskState.COMPLETED) {
            host.store.get(task.id)?.let { host.listener.onTransferCompleted(it) }
        }
        host.deleteSendCache(task)
    }

    private fun awaitVerified(session: SendSession, conn: PeerConnection): VerifiedMessage? {
        val deadline = System.currentTimeMillis() + BtConstants.VERIFY_TIMEOUT_MS
        synchronized(session.lock) {
            while (session.verified == null) {
                checkAbort(session)
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) {
                    throw TransferFailure(TransferReasonCode.VERIFY_TIMEOUT, "等待文件校验收超时")
                }
                if (!conn.isOpen) throw TransferFailure(TransferReasonCode.LINK_DISCONNECTED, "连接已断开")
                session.lock.wait(minOf(remaining, 500L))
            }
            return session.verified
        }
    }

    private fun checkAbort(session: SendSession) {
        if (session.cancelled) throw TaskCancelled()
        if (session.paused) throw TaskPaused()
    }

    private class TaskCancelled : Exception()
    private class TaskPaused : Exception()
    private class TaskRejected(message: String) : Exception(message)
}
