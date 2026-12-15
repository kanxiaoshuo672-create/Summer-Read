package com.dsh.watchreader.repository

import com.dsh.watchreader.data.preferences.BookIdentityStore
import com.dsh.watchreader.data.preferences.ReadingCollectionsStore
import com.dsh.watchreader.data.preferences.ShelfDataStore
import com.dsh.watchreader.data.preferences.WordCountDataStore
import com.dsh.watchreader.diagnostics.AppLog

/**
 * 书籍文件删除成功后的元数据清理。
 *
 * 调用点只有“文件已经真的删除”之后，因此文件删除失败时不会提前清掉进度/书签/
 * 合集关系。每一项独立清理：单项失败只记录并返回 false，不阻断其余项，避免一本
 * 书的坏数据让整个删除流程停在半途；调用方拿到 false 后仍应让书架重新校验。
 */
internal class BookDeletionCleanup(
    private val reading: ReadingStateStore,
    private val bookmarks: BookmarkStore,
    private val collections: ReadingCollectionsStore,
    private val wordCounts: WordCountDataStore,
    private val shelf: ShelfDataStore,
    private val identities: BookIdentityStore? = null,
) {
    private companion object {
        const val TAG = "BookDelete"
    }

    fun cleanup(name: String): Boolean {
        var confirmed = true
        try {
            wordCounts.remove(name)
        } catch (error: Exception) {
            confirmed = false
            AppLog.w(TAG, "word count cleanup failed ${AppLog.errorClass(error)}")
        }
        try {
            bookmarks.clearBookmarks(name)
        } catch (error: Exception) {
            confirmed = false
            AppLog.w(TAG, "bookmark cleanup failed ${AppLog.errorClass(error)}")
        }
        try {
            reading.clearProgress(name)
        } catch (error: Exception) {
            confirmed = false
            AppLog.w(TAG, "progress cleanup failed ${AppLog.errorClass(error)}")
        }
        try {
            if (!collections.removeFromCollections(listOf(name))) confirmed = false
        } catch (error: Exception) {
            confirmed = false
            AppLog.w(TAG, "collection cleanup failed ${AppLog.errorClass(error)}")
        }
        try {
            // 删除后同名文件重新导入时，不应继承旧的自动合并豁免。
            if (!collections.setAutoIgnored(listOf(name), false)) confirmed = false
        } catch (error: Exception) {
            confirmed = false
            AppLog.w(TAG, "auto-ignore cleanup failed ${AppLog.errorClass(error)}")
        }
        try {
            if (!shelf.updatePinned(listOf(name), false)) confirmed = false
        } catch (error: Exception) {
            confirmed = false
            AppLog.w(TAG, "pinned cleanup failed ${AppLog.errorClass(error)}")
        }
        try {
            // 只解除当前文件名别名；历史时长、标题与内容指纹必须保留。
            if (identities != null && !identities.unlink(name)) confirmed = false
        } catch (error: Exception) {
            confirmed = false
            AppLog.w(TAG, "identity unlink failed ${AppLog.errorClass(error)}")
        }
        return confirmed
    }
}
