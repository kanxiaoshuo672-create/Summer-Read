package com.dsh.link

import android.content.Context
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.transfer.FileTransferManager
import java.io.File

/** Summer Link 自己保存 Summer Read 备份，并用最新一份展示阅读时长记录。 */
internal object LinkBackups {
    private const val DIRECTORY = "link-backups"
    private const val SNAPSHOT_FILE = "link-reading.json"

    @Synchronized
    fun publish(context: Context, task: TransferTask, temp: File): FileTransferManager.PublishResult {
        return try {
            if (!BtUtil.isBackupArchive(task.fileName)) {
                throw BackupArchiveException("不是 Summer Read 备份")
            }
            val parsed = LinkBackupArchive.parse(temp)
            val clean = BtUtil.sanitizeTransferFileName(task.fileName)
                ?: throw BackupArchiveException("备份文件名无效")
            val directory = directory(context)
            val target = uniqueTarget(directory, clean)
            copyAtomically(temp, target)
            val snapshot = parsed.copy(
                backupName = target.name,
                archiveSize = target.length(),
                receivedAt = System.currentTimeMillis(),
            )
            if (snapshot.hasStats) {
                try {
                    saveLatest(context, snapshot)
                } catch (error: Exception) {
                    target.delete()
                    throw error
                }
            }
            temp.delete()
            FileTransferManager.PublishResult(true, target.name)
        } catch (error: Exception) {
            FileTransferManager.PublishResult(false, reason = error.message ?: "保存备份失败")
        }
    }

    fun latest(context: Context): LinkReadingSnapshot? {
        val file = File(context.filesDir, SNAPSHOT_FILE)
        if (!file.isFile) return null
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return LinkReadingSnapshot.decode(text)
    }

    fun backupCount(context: Context): Int =
        directory(context, create = false).listFiles()?.count { it.isFile && it.name.endsWith(".zip", true) } ?: 0

    private fun directory(context: Context, create: Boolean = true): File {
        val directory = File(context.filesDir, DIRECTORY)
        if (create && !directory.exists() && !directory.mkdirs()) {
            throw BackupArchiveException("无法创建备份目录")
        }
        return directory
    }

    private fun uniqueTarget(directory: File, name: String): File {
        val base = name.removeSuffix(".zip")
        var target = File(directory, name)
        var index = 1
        while (target.exists() && index <= 999) {
            target = File(directory, "$base-$index.zip")
            index++
        }
        if (target.exists()) throw BackupArchiveException("同名备份过多")
        return target
    }

    private fun copyAtomically(source: File, target: File) {
        val part = File(target.parentFile, target.name + ".part")
        try {
            source.inputStream().use { input ->
                part.outputStream().use { output -> input.copyTo(output) }
            }
            if (!part.renameTo(target)) {
                throw BackupArchiveException("无法写入备份文件")
            }
        } catch (error: Exception) {
            part.delete()
            target.delete()
            throw error
        }
    }

    private fun saveLatest(context: Context, snapshot: LinkReadingSnapshot) {
        val file = File(context.filesDir, SNAPSHOT_FILE)
        val temp = File(context.filesDir, SNAPSHOT_FILE + ".tmp")
        temp.writeText(snapshot.encode(), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) {
                temp.delete()
                throw BackupArchiveException("无法保存阅读记录")
            }
        }
    }
}
