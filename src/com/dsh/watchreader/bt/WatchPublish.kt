package com.dsh.watchreader.bt

import android.content.Context
import com.dsh.srbt.BtUtil
import com.dsh.srbt.FileTransferManager
import com.dsh.srbt.TransferTask
import com.dsh.watchreader.Limits
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.contracts.BookPublishResult
import java.io.File

/**
 * Publishes a verified receive into the watch book directory. Nothing is ever overwritten:
 * a same-named book gets a numeric suffix under the same lock used by SAF import and upload.
 * This lives outside the Activity so a receive accepted from a notification still works.
 */
internal object WatchPublish {
    fun receiveLimit(name: String): Long = Limits.bookBytesFor(name, Limits.SAF_BYTES)

    fun publish(files: BookFileAccess, task: TransferTask, temp: File): FileTransferManager.PublishResult {
        val name = BtUtil.sanitizeFileName(task.fileName)
            ?: return FileTransferManager.PublishResult(false, reason = "文件名无效")
        val limit = Limits.bookBytesFor(name, Limits.SAF_BYTES)
        if (temp.length() > limit) {
            temp.delete()
            return FileTransferManager.PublishResult(false, reason = "超过该格式的大小上限")
        }
        val directory = files.bookDirectory()
        var target = File(directory, name)
        var index = 1
        while (index <= 99) {
            when (files.publish(temp, target, overwrite = false)) {
                BookPublishResult.Saved -> {
                    return FileTransferManager.PublishResult(true, target.name)
                }
                BookPublishResult.Conflict -> {
                    val dot = name.lastIndexOf('.')
                    val base = if (dot > 0) name.substring(0, dot) else name
                    val ext = if (dot > 0) name.substring(dot) else ""
                    target = File(directory, "$base-$index$ext")
                    index++
                }
                else -> return FileTransferManager.PublishResult(false, reason = "保存失败")
            }
        }
        return FileTransferManager.PublishResult(false, reason = "同名文件过多")
    }
}
