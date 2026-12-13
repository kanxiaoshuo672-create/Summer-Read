package com.dsh.srbt.transfer

import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.ResumePolicy
import com.dsh.srbt.model.TransferTask
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * 接收侧临时文件与发布边界。
 *
 * 只有 SHA-256 与 OFFER 完全一致的文件才会交给宿主发布；发布本身由宿主
 * （手表书库或手机下载目录）在自己的锁内完成，冲突处理不在这里复制。
 * 失败时负责关闭句柄并删除临时文件，避免残留影响下一次传输。
 */
internal class TransferFilePublisher(
    private val publish: (TransferTask, File) -> FileTransferManager.PublishResult,
) {
    data class Prepared(val file: File, val channel: FileChannel, val offset: Long)

    /**
     * 接收端以自己持久化的 confirmedOffset 为准恢复；绝不使用对端声称的偏移。
     * 返回的 channel 由调用方在会话结束/失败时关闭。
     */
    fun prepare(task: TransferTask, temp: File): Prepared {
        temp.parentFile?.mkdirs()
        val safe = ResumePolicy.safeOffset(
            task.confirmedOffset,
            if (temp.isFile) temp.length() else 0L,
            task.size,
            task.chunkSize,
        )
        RandomAccessFile(temp, "rw").use { it.setLength(safe) }
        val channel = FileOutputStream(temp, true).channel
        return Prepared(temp, channel, safe)
    }

    fun sha256(temp: File): String = BtUtil.sha256(temp)

    fun matches(temp: File, expectedSha: String): Boolean {
        val actual = sha256(temp)
        return actual.equals(expectedSha, ignoreCase = true)
    }

    fun publish(task: TransferTask, temp: File): FileTransferManager.PublishResult = try {
        publish.invoke(task, temp)
    } catch (error: Exception) {
        FileTransferManager.PublishResult(false, reason = error.message ?: "保存失败")
    }

    fun discard(temp: File?) {
        runCatching { temp?.delete() }
    }
}
