package com.dsh.srbt

import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * File sender and receiver state machines. All wire traffic goes through an already promoted
 * [PeerConnection]; the manager binds exactly one connection at a time.
 *
 * Correctness rules:
 *  - receive bytes are forced to disk before the cumulative ACK and the persisted offset;
 *  - resume starts at the receiver's durable offset, never at an in-memory offset;
 *  - a file is published only after its full SHA-256 matches the offer;
 *  - the receiver is the authority for the resume offset, so a reconnecting sender can never
 *    write over bytes the receiver has not acknowledged.
 */
class FileTransferManager(
    context: Context,
    private val identity: BtIdentity,
    private val store: TaskStore,
    private val listener: Listener,
) {
    interface Listener {
        fun onOffer(task: TransferTask)
        fun onTaskChanged(task: TransferTask)
        fun onTransferCompleted(task: TransferTask)
        fun onNotice(message: String)
        fun publish(task: TransferTask, temp: File): PublishResult
    }

    data class PublishResult(val ok: Boolean, val savedName: String? = null, val reason: String? = null)

    private val appContext = context.applicationContext
    private val sendCache = File(appContext.cacheDir, "bt-src").apply { mkdirs() }
    private val wakeLock: PowerManager.WakeLock? = runCatching {
        (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SummerRead:bt-transfer")
            ?.apply { setReferenceCounted(false) }
    }.getOrNull()
    private val preparePool = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "srbt-prepare").apply { isDaemon = true }
    }
    private val sendQueue = LinkedBlockingQueue<String>()
    private val offerTimer = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "srbt-offer").apply { isDaemon = true }
    }
    private val queuedIds = ConcurrentHashMap.newKeySet<String>()
    private val sendSessions = ConcurrentHashMap<String, SendSession>()
    private val receiveSessions = ConcurrentHashMap<String, ReceiveSession>()

    @Volatile private var connection: PeerConnection? = null
    @Volatile private var running = true
    @Volatile var autoAccept: Boolean = false
    /** Optional per-format receive limit supplied by the host app (watch TXT/EPUB limits). */
    @Volatile var sizeLimit: (String) -> Long = { BtConstants.MAX_FILE_BYTES }

    private val worker = Thread({ sendLoop() }, "srbt-send").apply { isDaemon = true }

    init {
        store.cleanupOrphans()
        cleanupSendCache()
        worker.start()
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld != true) wakeLock?.acquire(30L * 60L * 1000L)
        }
    }

    private fun releaseWakeIfIdle() {
        val active = sendSessions.isNotEmpty() || receiveSessions.isNotEmpty() ||
            store.all().any { it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT }
        if (!active) {
            runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        }
    }

    fun hasActiveTransfer(): Boolean =
        sendSessions.isNotEmpty() || receiveSessions.isNotEmpty() ||
            store.all().any { it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT }

    fun bind(connection: PeerConnection) {
        this.connection = connection
        resumeQueuedSends()
    }

    fun unbind() {
        connection = null
        // Do not mark these as user-cancelled: a dropped link must stay resumable. The worker
        // notices the closed socket and records INTERRUPTED with the last acknowledged offset.
        sendSessions.values.forEach { session ->
            synchronized(session.lock) { session.lock.notifyAll() }
        }
        receiveSessions.values.forEach { session -> runCatching { session.channel.close() } }
        sendSessions.clear()
        receiveSessions.clear()
        releaseWakeIfIdle()
        store.all()
            .filter {
                it.direction == TaskDirection.SEND &&
                    (it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT)
            }
            .forEach { updateTask(it.id) { task -> task.copy(state = TaskState.INTERRUPTED) } }
        store.all()
            .filter { it.direction == TaskDirection.RECEIVE && it.state == TaskState.TRANSFERRING }
            .forEach { updateTask(it.id) { task -> task.copy(state = TaskState.INTERRUPTED) } }
        releaseWakeIfIdle()
    }

    fun onFrame(frame: Frame) {
        try {
            when (frame.type) {
                MessageType.OFFER -> onOffer(Messages.parseOffer(frame.payload))
                MessageType.ACCEPT -> onAccept(Messages.parseAccept(frame.payload))
                MessageType.REJECT -> {
                    val (taskId, reason) = Messages.parseReject(frame.payload)
                    onReject(taskId, reason)
                }
                MessageType.CHUNK -> onChunk(Messages.parseChunk(frame.payload))
                MessageType.ACK -> onAck(Messages.parseAck(frame.payload))
                MessageType.DONE -> onDone(frame.payload)
                MessageType.VERIFIED -> onVerified(Messages.parseVerified(frame.payload))
                MessageType.CANCEL -> {
                    val (taskId, reason) = Messages.parseCancel(frame.payload)
                    onPeerCancel(taskId, reason)
                }
                MessageType.PAUSE -> {
                    val (taskId, reason) = Messages.parseCancel(frame.payload)
                    onPeerPause(taskId, reason)
                }
                MessageType.BUSY -> listener.onNotice("对方忙：${Messages.parseReason(frame.payload)}")
            }
        } catch (error: BtProtocolException) {
            listener.onNotice("收到异常数据包：${error.message ?: "格式错误"}")
        } catch (error: Exception) {
            listener.onNotice("处理传输消息失败：${error.message ?: "未知错误"}")
        }
    }

    fun enqueueFiles(files: List<File>) {
        if (files.isEmpty()) return
        val accepted = files.filter { BtUtil.supportedBook(it.name) && it.isFile }
        accepted.take(BtConstants.MAX_FILES_PER_QUEUE).forEach { file ->
            val task = TransferTask(
                id = UUID.randomUUID().toString(),
                direction = TaskDirection.SEND,
                peerId = connection?.peer?.deviceId ?: "",
                peerName = connection?.peer?.name ?: "",
                fileName = BtUtil.sanitizeFileName(file.name) ?: return@forEach,
                size = file.length(),
                sha256 = "",
                mime = mimeFor(file.name),
                state = TaskState.PREPARING,
                localPath = file.absolutePath,
            )
            store.upsert(task)
            listener.onTaskChanged(task)
            preparePool.execute { prepareLocal(task, file) }
        }
    }

    fun enqueueUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        uris.take(BtConstants.MAX_FILES_PER_QUEUE).forEach { uri ->
            val name = queryDisplayName(uri) ?: return@forEach
            val clean = BtUtil.sanitizeFileName(name) ?: return@forEach
            val task = TransferTask(
                id = UUID.randomUUID().toString(),
                direction = TaskDirection.SEND,
                peerId = connection?.peer?.deviceId ?: "",
                peerName = connection?.peer?.name ?: "",
                fileName = clean,
                size = querySize(uri),
                sha256 = "",
                mime = mimeFor(clean),
                state = TaskState.PREPARING,
                sourceUri = uri.toString(),
                localPath = File(sendCache, "${UUID.randomUUID()}.bin").absolutePath,
            )
            store.upsert(task)
            listener.onTaskChanged(task)
            preparePool.execute { prepareUri(task, uri) }
        }
    }

    fun acceptOffer(taskId: String, accept: Boolean, rejectReason: String = "接收方拒绝") {
        val task = store.findReceive(taskId) ?: return
        if (!accept) {
            updateTask(taskId) { it.copy(state = TaskState.CANCELLED, error = rejectReason) }
            connection?.send(MessageType.REJECT, Messages.encodeReject(taskId, rejectReason))
            return
        }
        val temp = task.localPath?.let(::File) ?: store.tempFile(taskId)
        temp.parentFile?.mkdirs()
        val safe = ResumePolicy.safeOffset(task.confirmedOffset, if (temp.isFile) temp.length() else 0L, task.size, task.chunkSize)
        try {
            RandomAccessFile(temp, "rw").use { it.setLength(safe) }
            val channel = FileOutputStream(temp, true).channel
            val session = ReceiveSession(taskId, temp, channel, safe, (safe / task.chunkSize).toInt())
            receiveSessions[taskId] = session
            acquireWakeLock()
            updateTask(taskId) {
                it.copy(
                    state = TaskState.TRANSFERRING,
                    confirmedOffset = safe,
                    localPath = temp.absolutePath,
                    error = null,
                    startedAt = System.currentTimeMillis(),
                )
            }
            val ok = connection?.send(
                MessageType.ACCEPT,
                Messages.encodeAccept(FileAccept(taskId, safe, task.chunkSize, BtConstants.WINDOW_CHUNKS)),
            ) ?: false
            if (!ok) {
                receiveSessions.remove(taskId)
                runCatching { channel.close() }
                updateTask(taskId) { it.copy(state = TaskState.INTERRUPTED) }
            }
        } catch (error: Exception) {
            updateTask(taskId) { it.copy(state = TaskState.FAILED, error = "无法创建临时文件") }
            connection?.send(MessageType.REJECT, Messages.encodeReject(taskId, "接收端无法写入文件"))
        }
    }

    fun cancelTask(taskId: String) {
        val task = store.get(taskId) ?: return
        if (task.state == TaskState.COMPLETED) return
        if (task.direction == TaskDirection.SEND) {
            sendSessions[taskId]?.let { synchronized(it.lock) { it.cancelled = true; it.lock.notifyAll() } }
            queuedIds.remove(taskId)
            updateTask(taskId) { it.copy(state = TaskState.CANCELLED) }
            connection?.send(MessageType.CANCEL, Messages.encodeCancel(taskId, "发送方取消"))
            deleteSendCache(task)
        } else {
            receiveSessions.remove(taskId)?.let { runCatching { it.channel.close() } }
            store.tempFile(taskId).delete()
            updateTask(taskId) { it.copy(state = TaskState.CANCELLED) }
            connection?.send(MessageType.CANCEL, Messages.encodeCancel(taskId, "接收方取消"))
        }
    }

    fun pauseTask(taskId: String) {
        val task = store.get(taskId) ?: return
        if (task.state != TaskState.TRANSFERRING && task.state != TaskState.WAITING_ACCEPT) return
        updateTask(taskId) { it.copy(state = TaskState.PAUSED) }
        connection?.send(MessageType.PAUSE, Messages.encodeCancel(taskId, "暂停"))
        sendSessions[taskId]?.let { synchronized(it.lock) { it.paused = true; it.lock.notifyAll() } }
        receiveSessions.remove(taskId)?.let { runCatching { it.channel.close() } }
        releaseWakeIfIdle()
    }

    /** Re-queues a failed or paused send; resume is always re-negotiated with the receiver. */
    fun retryTask(taskId: String) {
        val task = store.get(taskId) ?: return
        when (task.direction) {
            TaskDirection.SEND -> {
                if (task.localPath == null || !File(task.localPath).isFile) {
                    updateTask(taskId) { it.copy(state = TaskState.FAILED, error = "源文件已不可用") }
                    return
                }
                if (task.sha256.length != 64 || task.size < 0) {
                    updateTask(taskId) {
                        it.copy(state = TaskState.FAILED, error = "上次准备未完成，请重新选择文件发送")
                    }
                    return
                }
                updateTask(taskId) { it.copy(state = TaskState.QUEUED, error = null) }
                enqueueSend(taskId)
            }
            TaskDirection.RECEIVE ->
                updateTask(taskId) { it.copy(state = TaskState.INTERRUPTED, error = null) }
        }
    }

    /** 返回是否真的自动续传；legacy 明文连接必须由用户手动重试。 */
    fun resumeQueuedSends(): Boolean {
        val current = connection ?: return false
        if (!TransferAcceptPolicy.canAutoResumeSend(current.encrypted)) return false
        store.all()
            .filter {
                it.direction == TaskDirection.SEND &&
                    (it.state == TaskState.QUEUED || it.state == TaskState.INTERRUPTED)
            }
            .forEach { enqueueSend(it.id) }
        return true
    }

    fun hasPendingSends(): Boolean = store.all().any {
        it.direction == TaskDirection.SEND &&
            (it.state == TaskState.QUEUED || it.state == TaskState.INTERRUPTED)
    }

    fun shutdown() {
        running = false
        worker.interrupt()
        preparePool.shutdownNow()
        offerTimer.shutdownNow()
        sendSessions.values.forEach { synchronized(it.lock) { it.cancelled = true; it.lock.notifyAll() } }
        receiveSessions.values.forEach { runCatching { it.channel.close() } }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        sendQueue.clear()
    }

    private fun prepareLocal(task: TransferTask, file: File) {
        try {
            if (file.length() > BtConstants.MAX_FILE_BYTES) {
                updateTask(task.id) { it.copy(state = TaskState.FAILED, error = "文件超过 256 MiB") }
                return
            }
            val sha = BtUtil.sha256(file)
            val ready = updateTask(task.id) {
                it.copy(
                    size = file.length(),
                    sha256 = sha,
                    state = TaskState.QUEUED,
                    localPath = file.absolutePath,
                    error = null,
                )
            }
            if (ready != null) enqueueSend(task.id)
        } catch (error: Exception) {
            updateTask(task.id) { it.copy(state = TaskState.FAILED, error = "读取文件失败：${error.message ?: "IO 错误"}") }
        }
    }

    private fun prepareUri(task: TransferTask, uri: Uri) {
        val target = task.localPath?.let(::File) ?: return
        try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            var total = 0L
            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("无法打开文件")
            input.use { source ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > BtConstants.MAX_FILE_BYTES) throw IOException("文件超过 256 MiB")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            val sha = BtUtil.hex(digest.digest())
            val ready = updateTask(task.id) {
                it.copy(
                    size = total,
                    sha256 = sha,
                    state = TaskState.QUEUED,
                    localPath = target.absolutePath,
                    error = null,
                )
            }
            if (ready != null) enqueueSend(task.id)
        } catch (error: Exception) {
            target.delete()
            updateTask(task.id) { it.copy(state = TaskState.FAILED, error = "读取文件失败：${error.message ?: "IO 错误"}") }
        }
    }

    private fun enqueueSend(taskId: String) {
        if (queuedIds.add(taskId)) sendQueue.offer(taskId)
    }

    private fun sendLoop() {
        while (running) {
            val id = try {
                sendQueue.take()
            } catch (_: InterruptedException) {
                return
            }
            queuedIds.remove(id)
            val task = store.get(id) ?: continue
            if (task.state != TaskState.QUEUED && task.state != TaskState.INTERRUPTED) continue
            val conn = connection ?: run {
                updateTask(id) { it.copy(state = TaskState.INTERRUPTED) }
                continue
            }
            try {
                sendOne(task, conn)
            } catch (_: TaskCancelled) {
                updateTask(id) { it.copy(state = TaskState.CANCELLED) }
            } catch (_: TaskPaused) {
                updateTask(id) { it.copy(state = TaskState.PAUSED) }
            } catch (error: TaskRejected) {
                updateTask(id) { it.copy(state = TaskState.FAILED, error = error.message) }
            } catch (error: Exception) {
                updateTask(id) {
                    it.copy(
                        state = TaskState.INTERRUPTED,
                        error = error.message ?: "传输中断",
                    )
                }
            }
        }
    }

    private fun sendOne(task: TransferTask, conn: PeerConnection) {
        val source = task.localPath?.let(::File)
        if (source == null || !source.isFile) {
            updateTask(task.id) { it.copy(state = TaskState.FAILED, error = "源文件已不可用") }
            return
        }
        if (task.sha256.length != 64 || task.size < 0) {
            updateTask(task.id) { it.copy(state = TaskState.FAILED, error = "文件准备不完整") }
            return
        }
        val session = SendSession(task.id, task.size, task.chunkSize)
        sendSessions[task.id] = session
        acquireWakeLock()
        try {
            updateTask(task.id) {
                it.copy(state = TaskState.WAITING_ACCEPT, peerId = conn.peer.deviceId, peerName = conn.peer.name, error = null)
            }
            val offered = conn.send(
                MessageType.OFFER,
                Messages.encodeOffer(
                    FileOffer(task.id, task.fileName, task.size, task.sha256, task.chunkSize, task.mime),
                ),
            )
            if (!offered) throw IOException("连接已断开")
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
            updateTask(task.id) {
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
                throw IOException("连接已断开")
            }
            val verified = awaitVerified(session, conn)
            if (verified?.ok == true) {
                updateTask(task.id) {
                    it.copy(state = TaskState.COMPLETED, confirmedOffset = task.size, savedName = verified.savedName)
                }
                store.get(task.id)?.let { listener.onTransferCompleted(it) }
                deleteSendCache(task)
            } else {
                updateTask(task.id) {
                    it.copy(state = TaskState.FAILED, error = verified?.reason ?: "文件校验失败")
                }
            }
        } finally {
            sendSessions.remove(task.id)
            releaseWakeIfIdle()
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
                awaitWindow(session, conn, source, task)
                val remaining = task.size - session.nextOffset
                val count = minOf(task.chunkSize.toLong(), remaining).toInt()
                input.seek(session.nextOffset)
                input.readFully(buffer, 0, count)
                val data = if (count == buffer.size) buffer.copyOf() else buffer.copyOf(count)
                val sent = conn.send(
                    MessageType.CHUNK,
                    Messages.encodeChunk(task.id, seq, session.nextOffset, data),
                )
                if (!sent) throw IOException("连接已断开")
                session.nextOffset += count
                seq++
            }
        }
    }

    private fun awaitWindow(
        session: SendSession,
        conn: PeerConnection,
        source: File,
        task: TransferTask,
    ) {
        var retries = 0
        while (true) {
            checkAbort(session)
            if (!conn.isOpen) throw IOException("连接已断开")
            val inFlight = chunksInFlight(session)
            if (inFlight < session.window.coerceAtLeast(1)) return
            val timedOut = synchronized(session.lock) {
                val elapsed = System.currentTimeMillis() - session.lastAckAt
                if (elapsed >= BtConstants.ACK_TIMEOUT_MS) {
                    true
                } else {
                    session.lock.wait((BtConstants.ACK_TIMEOUT_MS - elapsed).coerceAtLeast(1))
                    false
                }
            }
            checkAbort(session)
            if (timedOut) {
                retries++
                if (retries > BtConstants.SEND_RETRIES) throw IOException("等待接收确认超时")
                resendUnacked(session, conn, task)
                synchronized(session.lock) { session.lastAckAt = System.currentTimeMillis() }
            }
        }
    }

    private fun awaitAllAcked(session: SendSession, conn: PeerConnection) {
        var retries = 0
        while (session.ackedOffset < session.size) {
            checkAbort(session)
            if (!conn.isOpen) throw IOException("连接已断开")
            val timedOut = synchronized(session.lock) {
                val elapsed = System.currentTimeMillis() - session.lastAckAt
                if (elapsed >= BtConstants.ACK_TIMEOUT_MS) {
                    true
                } else {
                    session.lock.wait((BtConstants.ACK_TIMEOUT_MS - elapsed).coerceAtLeast(1))
                    false
                }
            }
            checkAbort(session)
            if (timedOut) {
                retries++
                if (retries > BtConstants.SEND_RETRIES) throw IOException("传输确认超时")
                resendUnacked(session, conn, null)
                synchronized(session.lock) { session.lastAckAt = System.currentTimeMillis() }
            }
        }
    }

    private fun resendUnacked(session: SendSession, conn: PeerConnection, task: TransferTask?) {
        val path = task?.localPath ?: store.get(session.taskId)?.localPath ?: return
        val source = File(path)
        if (!source.isFile) return
        val chunkSize = session.chunkSize
        RandomAccessFile(source, "r").use { input ->
            var offset = session.ackedOffset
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

    private fun chunksInFlight(session: SendSession): Int {
        if (session.nextOffset <= session.ackedOffset) return 0
        val diff = session.nextOffset - session.ackedOffset
        return ((diff + session.chunkSize - 1) / session.chunkSize).toInt()
    }

    private fun awaitAccept(session: SendSession, conn: PeerConnection): FileAccept {
        val deadline = System.currentTimeMillis() + BtConstants.OFFER_TIMEOUT_MS
        synchronized(session.lock) {
            while (session.accept == null && session.rejected == null && session.verified == null) {
                checkAbort(session)
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) throw IOException("对方未确认接收")
                if (!conn.isOpen) throw IOException("连接已断开")
                session.lock.wait(minOf(remaining, 500L))
            }
            session.rejected?.let { throw TaskRejected(it) }
            session.verified?.let {
                // The receiver already has this exact file (for example the final VERIFIED frame
                // was lost). Treat the offer as acknowledged instead of waiting for a new ACCEPT.
                return FileAccept(session.taskId, session.size, session.chunkSize, 1)
            }
            return session.accept ?: throw IOException("对方未确认接收")
        }
    }

    private fun finishSend(task: TransferTask, verified: VerifiedMessage) {
        if (verified.ok) {
            updateTask(task.id) {
                it.copy(state = TaskState.COMPLETED, confirmedOffset = task.size, savedName = verified.savedName)
            }
            store.get(task.id)?.let { listener.onTransferCompleted(it) }
            deleteSendCache(task)
        } else {
            updateTask(task.id) {
                it.copy(state = TaskState.FAILED, error = verified.reason ?: "文件校验失败")
            }
        }
    }

    private fun awaitVerified(session: SendSession, conn: PeerConnection): VerifiedMessage? {
        val deadline = System.currentTimeMillis() + BtConstants.VERIFY_TIMEOUT_MS
        synchronized(session.lock) {
            while (session.verified == null) {
                checkAbort(session)
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) throw IOException("等待文件校验收超时")
                if (!conn.isOpen) throw IOException("连接已断开")
                session.lock.wait(minOf(remaining, 500L))
            }
            return session.verified
        }
    }

    private fun checkAbort(session: SendSession) {
        if (session.cancelled) throw TaskCancelled()
        if (session.paused) throw TaskPaused()
    }

    private fun onAccept(accept: FileAccept) {
        val session = sendSessions[accept.taskId] ?: return
        if (accept.offset > session.size) return
        synchronized(session.lock) {
            session.accept = accept
            session.window = accept.window
            session.lock.notifyAll()
        }
    }

    private fun onReject(taskId: String, reason: String) {
        val session = sendSessions[taskId]
        if (session != null) {
            synchronized(session.lock) {
                session.rejected = reason
                session.lock.notifyAll()
            }
        } else {
            updateTask(taskId) { it.copy(state = TaskState.FAILED, error = reason) }
        }
    }

    private fun onAck(ack: AckMessage) {
        val session = sendSessions[ack.taskId] ?: return
        var advanced = false
        synchronized(session.lock) {
            if (ack.offset > session.ackedOffset) {
                session.ackedOffset = minOf(ack.offset, session.size)
                session.lastAckAt = System.currentTimeMillis()
                session.window = ack.window.coerceAtLeast(0)
                advanced = true
                session.lock.notifyAll()
            }
        }
        if (advanced) {
            val confirmed = session.ackedOffset
            updateTask(ack.taskId) { task ->
                if (task.state == TaskState.TRANSFERRING || task.state == TaskState.WAITING_ACCEPT) {
                    task.copy(state = TaskState.TRANSFERRING, confirmedOffset = confirmed)
                } else {
                    task
                }
            }
        }
    }

    private fun onVerified(verified: VerifiedMessage) {
        val session = sendSessions[verified.taskId]
        if (session != null) {
            synchronized(session.lock) {
                session.verified = verified
                session.lock.notifyAll()
            }
            return
        }
        // Late verification after the sender already released its session.
        updateTask(verified.taskId) {
            if (verified.ok) it.copy(state = TaskState.COMPLETED, confirmedOffset = it.size, savedName = verified.savedName)
            else it.copy(state = TaskState.FAILED, error = verified.reason ?: "文件校验失败")
        }
    }

    private fun onOffer(offer: FileOffer) {
        val conn = connection ?: return
        val safeName = BtUtil.sanitizeFileName(offer.fileName)
        if (safeName == null) {
            conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "不支持的文件类型"))
            return
        }
        val existing = store.findReceive(offer.taskId)
        if (existing != null) {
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
        }
        val limit = sizeLimit(safeName)
        if (offer.size > limit) {
            conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "超过该格式的大小上限"))
            return
        }
        val task = existing ?: TransferTask(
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
            localPath = store.tempFile(offer.taskId).absolutePath,
        )
        val free = BtUtil.freeBytes(appContext)
        val need = (offer.size - task.confirmedOffset).coerceAtLeast(0)
        if (free in 1 until need + BtConstants.MIN_FREE_SPACE_MARGIN) {
            store.upsert(task.copy(state = TaskState.FAILED, error = "存储空间不足"))
            conn.send(MessageType.REJECT, Messages.encodeReject(offer.taskId, "接收端存储空间不足"))
            return
        }
        if (existing == null) store.upsert(task)
        val resumable = existing != null && existing.state != TaskState.FAILED
        listener.onOffer(task)
        // 未确认/旧版对端不能自动接收；只有用户显式接受后才提升为可信设备。
        if (TransferAcceptPolicy.canAutoAccept(conn.trusted, autoAccept, resumable)) {
            acceptOffer(task.id, true)
        } else {
            offerTimer.schedule({
                val latest = store.get(task.id) ?: return@schedule
                if (latest.state == TaskState.WAITING_ACCEPT) {
                    updateTask(task.id) { it.copy(state = TaskState.INTERRUPTED, error = "等待确认超时") }
                }
            }, 70L, TimeUnit.SECONDS)
        }
    }

    private fun onChunk(chunk: ChunkPayload) {
        val session = receiveSessions[chunk.taskId] ?: return
        val task = store.get(chunk.taskId) ?: return
        if (session.closed) return
        if (chunk.data.size > task.chunkSize || chunk.offset > task.size ||
            chunk.offset + chunk.data.size > task.size
        ) {
            failReceive(session, "数据包越界")
            return
        }
        if (chunk.seq < session.expectedSeq || chunk.offset < session.offset) {
            sendAck(session)
            return
        }
        if (chunk.seq != session.expectedSeq || chunk.offset != session.offset) {
            sendAck(session)
            return
        }
        try {
            writeFully(session.channel, chunk.data, session.offset)
            session.channel.force(false)
            session.offset += chunk.data.size
            session.expectedSeq++
            val done = session.offset >= task.size
            if (session.expectedSeq % BtConstants.ACK_EVERY_CHUNKS == 0 || done) {
                // Persist the durable offset before telling the sender it is safe.
                updateTask(task.id) {
                    it.copy(state = TaskState.TRANSFERRING, confirmedOffset = session.offset)
                }
                sendAck(session)
            }
        } catch (error: IOException) {
            failReceive(session, "写入失败：${error.message ?: "存储空间不足"}")
        }
    }

    private fun onDone(payload: ByteArray) {
        val (taskId, sha) = Messages.parseDone(payload)
        val session = receiveSessions[taskId] ?: return
        val task = store.get(taskId) ?: return
        if (session.offset != task.size) {
            sendAck(session)
            return
        }
        runCatching { session.channel.close() }
        receiveSessions.remove(taskId)
        releaseWakeIfIdle()
        try {
            val actual = BtUtil.sha256(session.temp)
            if (!actual.equals(sha, ignoreCase = true) || !actual.equals(task.sha256, ignoreCase = true)) {
                session.temp.delete()
                updateTask(taskId) {
                    it.copy(state = TaskState.FAILED, confirmedOffset = 0L, error = "SHA-256 校验失败，请重试")
                }
                connection?.send(
                    MessageType.VERIFIED,
                    Messages.encodeVerified(VerifiedMessage(taskId, false, null, actual, "文件校验失败")),
                )
                listener.onNotice("文件校验失败：${task.fileName}")
                releaseWakeIfIdle()
                return
            }
            val result = try {
                listener.publish(task, session.temp)
            } catch (error: Exception) {
                PublishResult(false, reason = error.message ?: "保存失败")
            }
            if (!result.ok) {
                updateTask(taskId) { it.copy(state = TaskState.FAILED, error = result.reason ?: "保存失败") }
                connection?.send(
                    MessageType.VERIFIED,
                    Messages.encodeVerified(VerifiedMessage(taskId, false, null, actual, result.reason)),
                )
                releaseWakeIfIdle()
                return
            }
            val completed = updateTask(taskId) {
                it.copy(
                    state = TaskState.COMPLETED,
                    confirmedOffset = task.size,
                    savedName = result.savedName ?: task.fileName,
                    localPath = null,
                )
            }
            connection?.send(
                MessageType.VERIFIED,
                Messages.encodeVerified(
                    VerifiedMessage(taskId, true, result.savedName ?: task.fileName, actual, null),
                ),
            )
            completed?.let { listener.onTransferCompleted(it) }
            releaseWakeIfIdle()
        } catch (error: Exception) {
            updateTask(taskId) { it.copy(state = TaskState.FAILED, error = "校验或保存失败") }
            connection?.send(
                MessageType.VERIFIED,
                Messages.encodeVerified(VerifiedMessage(taskId, false, null, null, "校验或保存失败")),
            )
            releaseWakeIfIdle()
        }
    }

    private fun onPeerCancel(taskId: String, reason: String) {
        sendSessions[taskId]?.let { synchronized(it.lock) { it.cancelled = true; it.lock.notifyAll() } }
        receiveSessions.remove(taskId)?.let {
            runCatching { it.channel.close() }
            it.temp.delete()
        }
        releaseWakeIfIdle()
        updateTask(taskId) {
            if (it.state == TaskState.COMPLETED) it else it.copy(state = TaskState.CANCELLED, error = reason)
        }
    }

    private fun onPeerPause(taskId: String, reason: String) {
        sendSessions[taskId]?.let { synchronized(it.lock) { it.paused = true; it.lock.notifyAll() } }
        receiveSessions.remove(taskId)?.let { runCatching { it.channel.close() } }
        updateTask(taskId) { task ->
            if (task.state == TaskState.COMPLETED) task else task.copy(state = TaskState.PAUSED, error = reason)
        }
        releaseWakeIfIdle()
        listener.onNotice("对方暂停了传输")
    }

    private fun sendAck(session: ReceiveSession) {
        connection?.send(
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
        receiveSessions.remove(session.taskId)
        val conn = connection
        val disconnected = conn == null || !conn.isOpen
        updateTask(session.taskId) {
            it.copy(
                state = if (disconnected) TaskState.INTERRUPTED else TaskState.FAILED,
                error = if (disconnected) "连接中断，可继续" else reason,
            )
        }
        releaseWakeIfIdle()
        if (!disconnected) {
            conn?.send(MessageType.CANCEL, Messages.encodeCancel(session.taskId, reason))
            listener.onNotice("接收失败：$reason")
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

    private fun updateTask(id: String, block: (TransferTask) -> TransferTask): TransferTask? {
        val task = store.update(id, block) ?: return null
        listener.onTaskChanged(task)
        return task
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (_: Exception) {
        null
    } ?: uri.lastPathSegment

    private fun querySize(uri: Uri): Long = try {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else -1L }
    } catch (_: Exception) {
        -1L
    } ?: -1L

    private fun mimeFor(name: String): String =
        if (name.endsWith(".epub", ignoreCase = true)) "application/epub+zip" else "text/plain"

    private fun deleteSendCache(task: TransferTask) {
        val path = task.localPath ?: return
        val file = File(path)
        if (file.absolutePath.startsWith(sendCache.absolutePath)) file.delete()
    }

    private fun cleanupSendCache() {
        val referenced = store.all()
            .filter { it.direction == TaskDirection.SEND && it.localPath != null }
            .mapNotNull { it.localPath }
            .toSet()
        sendCache.listFiles().orEmpty().forEach { if (it.absolutePath !in referenced) it.delete() }
    }

    private class SendSession(val taskId: String, val size: Long, val chunkSize: Int) {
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

    private class ReceiveSession(
        val taskId: String,
        val temp: File,
        val channel: FileChannel,
        var offset: Long,
        var expectedSeq: Int,
    ) {
        @Volatile var closed = false
    }

    private class TaskCancelled : Exception()
    private class TaskPaused : Exception()
    private class TaskRejected(message: String) : Exception(message)
}
