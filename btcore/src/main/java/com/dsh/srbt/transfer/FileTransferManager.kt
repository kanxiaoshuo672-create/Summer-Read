package com.dsh.srbt.transfer

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.link.Frame
import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.model.AckMessage
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtIdentity
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.FileAccept
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferAcceptPolicy
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.model.VerifiedMessage
import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 蓝牙文件传输门面：绑定连接、转发帧、准备本地文件、维护唤醒锁与线程池。
 *
 * 9.3.1 起发送、接收、ACK/窗口、临时文件发布分别由
 * [SendTransferWorker]、[ReceiveTransferHandler]、[AckWindowController]、
 * [TransferFilePublisher] 负责；本类只做协调，传输协议和公开 API 保持不变。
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
    val store: TaskStore,
    val listener: Listener,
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
    private val offerTimer = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "srbt-offer").apply { isDaemon = true }
    }

    private val sessionRegistry = TransferSessionRegistry()
    private val windowController = AckWindowController()
    private val publisher = TransferFilePublisher(listener::publish)
    private val host = object : TransferHost {
        override val store get() = this@FileTransferManager.store
        override val listener get() = this@FileTransferManager.listener
        override val sessions get() = sessionRegistry
        override val ack get() = windowController
        override fun connection(): PeerConnection? = this@FileTransferManager.connection()
        override fun updateTask(id: String, block: (TransferTask) -> TransferTask): TransferTask? =
            this@FileTransferManager.updateTask(id, block)
        override fun acquireWakeLock() = this@FileTransferManager.acquireWakeLock()
        override fun releaseWakeIfIdle() = this@FileTransferManager.releaseWakeIfIdle()
        override fun deleteSendCache(task: TransferTask) = this@FileTransferManager.deleteSendCache(task)
    }
    private val sender = SendTransferWorker(host)
    private val receiver = ReceiveTransferHandler(
        host = host,
        publisher = publisher,
        offerTimer = offerTimer,
        freeBytes = { BtUtil.freeBytes(appContext) },
        sizeLimit = { sizeLimit },
        autoAccept = { autoAccept },
    )

    @Volatile private var connection: PeerConnection? = null
    @Volatile var autoAccept: Boolean = false
    /** Optional per-format receive limit supplied by the host app (watch TXT/EPUB limits). */
    @Volatile var sizeLimit: (String) -> Long = { BtConstants.MAX_FILE_BYTES }

    init {
        store.cleanupOrphans()
        cleanupSendCache()
        sender.start()
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld != true) wakeLock?.acquire(30L * 60L * 1000L)
        }
    }

    private fun releaseWakeIfIdle() {
        val active = sessionRegistry.hasActiveSessions() ||
            store.all().any { it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT }
        if (!active) {
            runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        }
    }

    fun hasActiveTransfer(): Boolean =
        sessionRegistry.hasActiveSessions() ||
            store.all().any { it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT }

    private fun connection(): PeerConnection? = connection

    fun bind(connection: PeerConnection) {
        this.connection = connection
        resumeQueuedSends()
    }

    fun unbind() {
        connection = null
        // Do not mark these as user-cancelled: a dropped link must stay resumable. The worker
        // notices the closed socket and records INTERRUPTED with the last acknowledged offset.
        sessionRegistry.sendSessions().forEach { session ->
            synchronized(session.lock) { session.lock.notifyAll() }
        }
        sessionRegistry.receiveSessions().forEach { session -> runCatching { session.channel.close() } }
        sessionRegistry.clearSends()
        sessionRegistry.clearReceives()
        releaseWakeIfIdle()
        store.all()
            .filter {
                it.direction == TaskDirection.SEND &&
                    (it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT)
            }
            .forEach { updateTask(it.id) { task -> task.copy(state = TaskState.INTERRUPTED) } }
        store.all()
            .filter {
                it.direction == TaskDirection.RECEIVE &&
                    (it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT)
            }
            .forEach { updateTask(it.id) { task -> task.copy(state = TaskState.INTERRUPTED) } }
        releaseWakeIfIdle()
    }

    fun onFrame(frame: Frame) {
        try {
            when (frame.type) {
                MessageType.OFFER -> receiver.onOffer(Messages.parseOffer(frame.payload))
                MessageType.ACCEPT -> onAccept(Messages.parseAccept(frame.payload))
                MessageType.REJECT -> {
                    val (taskId, reason) = Messages.parseReject(frame.payload)
                    onReject(taskId, reason)
                }
                MessageType.CHUNK -> receiver.onChunk(Messages.parseChunk(frame.payload))
                MessageType.ACK -> onAck(Messages.parseAck(frame.payload))
                MessageType.DONE -> receiver.onDone(frame.payload)
                MessageType.VERIFIED -> onVerified(Messages.parseVerified(frame.payload))
                MessageType.CANCEL -> {
                    val (taskId, reason) = Messages.parseCancel(frame.payload)
                    receiver.onPeerCancel(taskId, reason)
                }
                MessageType.PAUSE -> {
                    val (taskId, reason) = Messages.parseCancel(frame.payload)
                    receiver.onPeerPause(taskId, reason)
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
        val accepted = files.filter { it.isFile && BtUtil.supportedBook(it.name) }
        accepted.take(BtConstants.MAX_FILES_PER_QUEUE).forEach { file ->
            enqueueLocalFile(file, allowBackup = false, requireBackup = false)
        }
    }

    /** 发送一枚 Summer Read 备份 ZIP；和书籍共用同一套校验、续传与保存流程。 */
    fun enqueueBackup(file: File) {
        enqueueLocalFile(file, allowBackup = true, requireBackup = true)
    }

    private fun enqueueLocalFile(file: File, allowBackup: Boolean, requireBackup: Boolean) {
        if (!file.isFile) return
        val clean = if (allowBackup) {
            BtUtil.sanitizeTransferFileName(file.name)
        } else {
            BtUtil.sanitizeFileName(file.name)
        } ?: return
        if (requireBackup && !BtUtil.isBackupArchive(clean)) return
        if (!requireBackup && !BtUtil.supportedBook(clean)) return
        val task = TransferTask(
            id = UUID.randomUUID().toString(),
            direction = TaskDirection.SEND,
            peerId = connection?.peer?.deviceId ?: "",
            peerName = connection?.peer?.name ?: "",
            fileName = clean,
            size = file.length(),
            sha256 = "",
            mime = mimeFor(clean),
            state = TaskState.PREPARING,
            localPath = file.absolutePath,
        )
        store.upsert(task)
        listener.onTaskChanged(task)
        preparePool.execute { prepareLocal(task, file) }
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
        receiver.acceptOffer(taskId, accept, rejectReason)
    }

    fun cancelTask(taskId: String) {
        val task = store.get(taskId) ?: return
        if (task.state == TaskState.COMPLETED) return
        if (task.direction == TaskDirection.SEND) {
            sessionRegistry.send(taskId)?.let { synchronized(it.lock) { it.cancelled = true; it.lock.notifyAll() } }
            sender.forget(taskId)
            updateTask(taskId) { it.copy(state = TaskState.CANCELLED) }
            connection?.send(MessageType.CANCEL, Messages.encodeCancel(taskId, "发送方取消"))
            deleteSendCache(task)
        } else {
            sessionRegistry.removeReceive(taskId)?.let { runCatching { it.channel.close() } }
            store.tempFile(taskId).delete()
            updateTask(taskId) { it.copy(state = TaskState.CANCELLED) }
            connection?.send(MessageType.CANCEL, Messages.encodeCancel(taskId, "接收方取消"))
        }
    }

    /**
     * 从传输列表删除已结束的任务记录（完成/失败/取消）。
     *
     * 只删记录和发送侧临时缓存，不删除用户书库里的源书，也不删除接收完成后的
     * 已发布文件；进行中的任务必须先取消。
     */
    fun deleteTask(taskId: String): Boolean {
        val task = store.get(taskId) ?: return false
        if (!TransferRecoveryManager.canDelete(task.state)) return false
        sender.forget(taskId)
        sessionRegistry.removeReceive(taskId)?.let { runCatching { it.channel.close() } }
        deleteSendCache(task)
        store.remove(taskId)
        return true
    }

    fun pauseTask(taskId: String) {
        val task = store.get(taskId) ?: return
        if (task.state != TaskState.TRANSFERRING && task.state != TaskState.WAITING_ACCEPT) return
        updateTask(taskId) { it.copy(state = TaskState.PAUSED) }
        connection?.send(MessageType.PAUSE, Messages.encodeCancel(taskId, "暂停"))
        sessionRegistry.send(taskId)?.let { synchronized(it.lock) { it.paused = true; it.lock.notifyAll() } }
        sessionRegistry.removeReceive(taskId)?.let { runCatching { it.channel.close() } }
        releaseWakeIfIdle()
    }

    /**
     * Re-queues a failed or paused send; resume is always re-negotiated with the receiver.
     * 具体“能不能重试、失败原因”由 [TransferRecoveryManager] 判断。
     */
    fun retryTask(taskId: String) {
        val task = store.get(taskId) ?: return
        if (task.direction == TaskDirection.RECEIVE) {
            updateTask(taskId) { it.copy(state = TaskState.INTERRUPTED, error = null) }
            return
        }
        val sourceAvailable = task.localPath?.let { File(it).isFile } == true
        when (TransferRecoveryManager.retryAction(task, sourceAvailable)) {
            TransferRecoveryManager.RetryAction.REQUEUE -> {
                updateTask(taskId) { it.copy(state = TaskState.QUEUED, error = null) }
                sender.enqueue(taskId)
            }
            TransferRecoveryManager.RetryAction.FAIL_SOURCE_MISSING ->
                updateTask(taskId) { it.copy(state = TaskState.FAILED, error = "源文件已不可用") }
            TransferRecoveryManager.RetryAction.FAIL_NOT_PREPARED ->
                updateTask(taskId) {
                    it.copy(state = TaskState.FAILED, error = "上次准备未完成，请重新选择文件发送")
                }
            TransferRecoveryManager.RetryAction.IGNORE -> Unit
        }
    }

    /** 返回是否真的自动续传；legacy 明文连接必须由用户手动重试。 */
    fun resumeQueuedSends(): Boolean {
        val current = connection ?: return false
        if (!TransferAcceptPolicy.canAutoResumeSend(current.encrypted)) return false
        TransferRecoveryManager.resumableSends(store.all()).forEach { sender.enqueue(it.id) }
        return true
    }

    fun hasPendingSends(): Boolean = TransferRecoveryManager.resumableSends(store.all()).isNotEmpty()

    fun shutdown() {
        sender.shutdown()
        preparePool.shutdownNow()
        offerTimer.shutdownNow()
        sessionRegistry.sendSessions().forEach { synchronized(it.lock) { it.cancelled = true; it.lock.notifyAll() } }
        sessionRegistry.receiveSessions().forEach { runCatching { it.channel.close() } }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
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
            if (ready != null) sender.enqueue(task.id)
        } catch (error: Exception) {
            updateTask(task.id) { it.copy(state = TaskState.FAILED, error = "读取文件失败：${error.message ?: "IO 错误"}") }
        }
    }

    private fun prepareUri(task: TransferTask, uri: Uri) {
        val target = task.localPath?.let(::File) ?: return
        try {
            val digest = MessageDigest.getInstance("SHA-256")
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
            if (ready != null) sender.enqueue(task.id)
        } catch (error: Exception) {
            target.delete()
            updateTask(task.id) { it.copy(state = TaskState.FAILED, error = "读取文件失败：${error.message ?: "IO 错误"}") }
        }
    }

    private fun onAccept(accept: FileAccept) {
        val session = sessionRegistry.send(accept.taskId) ?: return
        windowController.applyAccept(session, accept)
    }

    private fun onReject(taskId: String, reason: String) {
        val session = sessionRegistry.send(taskId)
        if (session != null) {
            synchronized(session.lock) {
                session.rejected = reason
                session.lock.notifyAll()
            }
        } else {
            updateTask(taskId) { it.copy(state = TaskState.FAILED, error = reason) }
        }
    }

    private fun onAck(ackMessage: AckMessage) {
        val session = sessionRegistry.send(ackMessage.taskId) ?: return
        val confirmed = windowController.applyAck(session, ackMessage) ?: return
        updateTask(ackMessage.taskId) { task ->
            if (task.state == TaskState.TRANSFERRING || task.state == TaskState.WAITING_ACCEPT) {
                task.copy(state = TaskState.TRANSFERRING, confirmedOffset = confirmed)
            } else {
                task
            }
        }
    }

    private fun onVerified(verified: VerifiedMessage) {
        val session = sessionRegistry.send(verified.taskId)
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

    private fun mimeFor(name: String): String = when {
        name.endsWith(".epub", ignoreCase = true) -> "application/epub+zip"
        name.endsWith(".zip", ignoreCase = true) -> "application/zip"
        else -> "text/plain"
    }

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
}
