package com.dsh.watchreader.repository

import android.net.Uri
import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.BookSearch
import com.dsh.watchreader.backup.AnyRestorePreparation
import com.dsh.watchreader.backup.BackupCategory
import com.dsh.watchreader.backup.BackupContentPreview
import com.dsh.watchreader.backup.BackupProgressListener
import com.dsh.watchreader.backup.BackupSelection
import com.dsh.watchreader.backup.FullBackupExportResult
import com.dsh.watchreader.backup.FullRestorePreparation
import com.dsh.watchreader.backup.FullRestoreResult
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.data.preferences.DayBookReading
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.backup.RestoreRecoveryResult
import com.dsh.watchreader.reading.ReaderSessionCoordinator

internal interface BookCatalog {
    fun bookExists(name: String): Boolean
    fun bookSize(name: String): Long
    fun epubTitle(name: String): String?
    fun books(): List<ShelfBook>
    fun setPinned(name: String, pinned: Boolean)
    fun deleteBook(name: String): Boolean
    fun openBook(name: String): Book

    /** 已缓存的字数；文件大小或修改时间变化后视为失效。 */
    fun cachedWordCount(name: String): Long?

    /** 打开书籍统计字数并写入缓存；取消或失败返回 null。 */
    fun countWords(name: String): Long?

    /** 用已打开书籍算出的字数写入缓存。 */
    fun cacheWordCount(name: String, count: Long)

    /** 单本书已累计的阅读时长（秒），用于书详情展示。 */
    fun bookSeconds(name: String): Int
}

/** 手动合集 + 自动合并豁免；只做元数据读写，不碰书籍文件。 */
internal interface ReadingCollectionSource {
    fun collections(): List<ReadingCollection>
    fun collectionOf(book: String): ReadingCollection?
    fun assign(book: String, collection: String?): Boolean
    fun autoIgnored(): Set<String>
    fun setAutoIgnored(book: String, ignored: Boolean)
}

internal interface ShelfPreferencesStore {
    var shelfQuery: String
    var shelfOrder: List<String>
}

/** 阅读页只读设置 + 自动滚屏速度；测试可替换，不依赖 Android Context。 */
internal interface ReaderSettings {
    val current: ReadingSettings
    fun setAutoSpeed(value: Int)
    fun onboardingDone(): Boolean
    fun finishOnboarding()
}

internal interface ReadingStateStore {
    fun resumeBook(): String?
    fun clearResume(name: String)
    fun progress(name: String): ReadingProgress
    fun saveProgress(name: String, chapter: Int, offset: Int, percent: Int, title: String?, durable: Boolean = true): Boolean
    fun bookSeconds(name: String): Int
}

internal interface BookmarkStore {
    fun bookmarks(name: String): List<Bookmark>
    fun hasBookmark(name: String, chapter: Int, offset: Int): Boolean
    fun addBookmark(name: String, bookmark: Bookmark): Boolean
    fun removeBookmark(name: String, chapter: Int, offset: Int)
    fun clearBookmarks(name: String)
}

internal interface ReadingStatisticsSource {
    fun totalSeconds(): Int
    fun weekSecondsByDay(): List<Int>
    fun todayIndex(): Int

    /** 全部每日 × 单书明细（永久保留），供阅读记录详情页使用。 */
    fun dayBookStats(): List<DayBookReading>
}

internal interface ReadingBackupStore {
    fun exportToDownload(): String
    fun exportJson(): String
    fun exportCsv(): String
    fun previewCurrent(): ReadingBackupPreview
    fun prepareRestore(uri: Uri): ReadingRestorePreparation
    fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult
    fun restoreText(json: String?): ReadingRestoreResult

    /** 新版全量/单项备份入口；默认实现让只关心旧接口的测试替身保持编译。 */
    fun suggestedBackupName(selection: BackupSelection): String = "SummerRead-Backup.zip"

    fun previewBackup(
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): BackupContentPreview = throw UnsupportedOperationException("完整备份不可用")

    fun exportBackup(
        uri: Uri,
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): FullBackupExportResult = throw UnsupportedOperationException("完整备份不可用")

    fun exportBackupToDownloads(
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): FullBackupExportResult = throw UnsupportedOperationException("完整备份不可用")

    fun prepareAnyRestore(
        uri: Uri,
        onProgress: BackupProgressListener? = null,
    ): AnyRestorePreparation = throw UnsupportedOperationException("完整恢复不可用")

    fun applyFullRestore(
        preparation: FullRestorePreparation,
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): FullRestoreResult = throw UnsupportedOperationException("完整恢复不可用")

    fun discardFullRestore(preparation: FullRestorePreparation) = Unit

    fun fullBackupCategories(): List<BackupCategory> = BackupCategory.entries

    /** 启动时检查并处理上次被杀留下的恢复事务；默认实现让旧测试替身保持编译。 */
    fun recoverPendingRestore(): RestoreRecoveryResult? = null
}

internal interface BookImportStore {
    interface ImportBatch {
        fun cancel(): Int
        suspend fun run(
            tree: Uri?,
            uris: List<Uri>,
            progress: suspend (Int, Int, String) -> Unit,
            keepBoth: suspend (String) -> Boolean,
        ): ImportResult
    }

    fun newImport(): ImportBatch
}

internal data class ImportResult(val saved: Int, val total: Int, val oversize: Int)

internal interface TransferBookStore {
    fun booksDirectory(): java.io.File
    fun transferPage(): String?
    fun onBookDeleted(name: String)
}

internal interface BookSearchStore {
    fun searchBook(name: String, query: String): List<BookSearch.Result>
}

/** 每打开一本书创建一个独立会话协调器；由 Repository 提供存储依赖。 */
internal fun interface ReadingSessionFactory {
    fun create(book: String): ReaderSessionCoordinator
}
