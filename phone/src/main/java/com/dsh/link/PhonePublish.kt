package com.dsh.link

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.transfer.FileTransferManager
import com.dsh.srbt.model.TransferTask
import java.io.File

/**
 * Publishes a verified receive into the public Downloads folder. MediaStore never overwrites an
 * existing download; on a name collision the system creates "name (1).txt".
 */
object PhonePublish {
    fun publish(context: Context, task: TransferTask, temp: File): FileTransferManager.PublishResult {
        if (BtUtil.isBackupArchive(task.fileName)) {
            return LinkBackups.publish(context, task, temp)
        }
        val name = BtUtil.sanitizeFileName(task.fileName)
            ?: return FileTransferManager.PublishResult(false, reason = "文件名无效")
        if (temp.length() > task.size && task.size > 0) {
            // The temp file can never be longer than the offer; treat it as corruption.
            return FileTransferManager.PublishResult(false, reason = "临时文件大小异常")
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, task.mime)
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/SummerRead",
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri: Uri = try {
            resolver.insert(collection, values)
                ?: return FileTransferManager.PublishResult(false, reason = "无法创建下载文件")
        } catch (_: Exception) {
            return FileTransferManager.PublishResult(false, reason = "无法写入下载目录")
        }
        try {
            val output = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法打开输出流")
            output.use { target ->
                temp.inputStream().use { source -> source.copyTo(target) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            temp.delete()
            val savedName = displayName(context, uri) ?: name
            return FileTransferManager.PublishResult(true, savedName)
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            return FileTransferManager.PublishResult(false, reason = "保存失败：${error.message ?: "IO 错误"}")
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (_: Exception) {
        null
    }
}
