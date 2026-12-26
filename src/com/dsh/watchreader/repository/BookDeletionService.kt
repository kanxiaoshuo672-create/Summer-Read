package com.dsh.watchreader.repository

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.reading.txt.TxtArtifactStore

/**
 * 书籍删除的唯一业务入口。
 *
 * 顺序固定为“文件 -> TXT 缓存 -> 元数据”：文件删除失败时保留全部元数据，避免
 * 留下“书还在、进度却没了”的半删状态；文件确认不存在后才清理缓存和进度、书签、
 * 合集、置顶、身份别名。每一步都幂等，文件已删除时再次调用会继续完成未确认的
 * 元数据清理，因此失败后重复执行不会造成额外损坏，也不会产生重复删除。
 *
 * 局域网删除、书架删除和上传被拒绝后的清理都走这里，页面不重复实现删除流程。
 */
internal class BookDeletionService(
    private val files: BookFileAccess,
    private val reading: ReadingStateStore,
    private val cleanup: BookDeletionCleanup,
) {
    private companion object {
        const val TAG = "BookDelete"
    }

    fun delete(name: String): Boolean {
        val file = files.bookPath(name) ?: return false
        if (files.exists(file) && !files.delete(file)) return false
        return finish(name, file)
    }

    /** 兼容“调用方已经删除文件”的旧路径；仍执行同一套缓存与元数据清理。 */
    fun cleanupAfterFileRemoved(name: String): Boolean {
        val file = files.bookPath(name) ?: return false
        return finish(name, file)
    }

    private fun finish(name: String, file: java.io.File): Boolean {
        try {
            reading.clearResume(name)
        } catch (error: Exception) {
            AppLog.w(TAG, "resume cleanup failed ${AppLog.errorClass(error)}")
            return false
        }
        TxtArtifactStore.discard(file)
        val confirmed = cleanup.cleanup(name)
        if (!confirmed) {
            AppLog.w(TAG, "metadata cleanup incomplete; file is removed and retry is safe name=$name")
        }
        return confirmed
    }
}
