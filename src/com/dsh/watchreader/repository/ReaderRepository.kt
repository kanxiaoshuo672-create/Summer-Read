package com.dsh.watchreader.repository

import android.content.Context
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.AuxiliaryStores
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.reading.ReaderSessionCoordinator

internal data class ReadingProgress(
    val chapter: Int,
    val offset: Int,
    val percent: Int,
    val title: String,
    val lastRead: Long,
)

internal data class ShelfBook(
    val name: String,
    val pinned: Boolean,
    val progress: ReadingProgress,
    val seconds: Int,
)

/**
 * 阅读业务的组合层：只装配 Store / Repository，不创建备份实现，也不处理启动恢复。
 *
 * 依赖方向：Repository -> Data（实现由 AppCompositionRoot 注入）与 Repository -> Contracts。
 * 备份模块的创建、恢复事务和启动顺序由 app.AppCompositionRoot 负责，避免 Repository
 * 反向依赖 backup 的具体类。
 */
internal class ReaderRepository(
    app: Context,
    private val files: BookFiles,
    private val stores: ReaderStores,
    private val auxiliary: AuxiliaryStores,
    private val settings: ReaderSettings,
) {
    val reading: ReadingStateStore = ReadingProgressRepository(
        files, stores.progress, stores.sessions, stores.statistics,
    )
    val bookmarks: BookmarkStore = BookmarkRepository(stores.bookmarks)
    val catalog: CatalogRepository = CatalogRepository(
        app, files, reading, stores.shelf, stores.shelfMetadata, auxiliary.wordCounts, bookmarks,
        BookDeletionCleanup(reading, bookmarks, stores.collections, auxiliary.wordCounts, stores.shelf, stores.identities),
        { settings.current.txtChapterLimit },
    )
    val imports: BookImportStore = BookImportRepository(app, files)
    val collections: ReadingCollectionSource = ReadingCollectionRepository(stores.collections)
    val stats: ReadingStatisticsSource = ReadingStatsRepository(stores.statistics)
    val shelf: ShelfPreferencesStore = ShelfPreferencesRepository(ShelfPreferences(auxiliary.shelfView))

    /** 会话协调器共享统计/会话 Store，保证结算和备份恢复使用同一把事务锁。 */
    fun newReadingSession(book: String): ReaderSessionCoordinator {
        files.bookFile(book)?.let { file ->
            stores.identities.ensure(book, "${file.length()}:${file.lastModified()}")
        }
        return ReaderSessionCoordinator(book, stores.statistics, stores.sessions)
    }

    /** 启动/恢复后刷新当前文件别名，并把旧版按书名统计幂等迁移到 bookId。 */
    fun prepareReadingStatistics() {
        val scans = files.list().map { file ->
            com.dsh.watchreader.data.preferences.BookIdentityScan(
                file.name, "${file.length()}:${file.lastModified()}",
            )
        }
        stores.identities.sync(scans)
        stores.statistics.migrateLegacy(scans.map { it.name }.toSet())
    }
}
