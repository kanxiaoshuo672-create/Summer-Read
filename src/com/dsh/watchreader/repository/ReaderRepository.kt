package com.dsh.watchreader.repository

import android.content.Context
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.AuxiliaryStores
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.backup.ReadingBackupManager
import com.dsh.watchreader.backup.ReadingBackupRepository
import com.dsh.watchreader.backup.RestoreRecoveryResult
import com.dsh.watchreader.backup.SharedPreferencesReadingStore
import com.dsh.watchreader.reading.ReaderSessionCoordinator
import com.dsh.watchreader.reading.ReadingSessionRecovery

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
 * 组合根：只装配实现，不包含业务规则。
 *
 * 所有 Store 共享同一个 reader 文件事务锁；备份管理器也复用该锁。
 */
internal class ReaderRepository(context: Context) {
    private val app = context.applicationContext
    private val files = BookFiles(app)
    private val stores = ReaderStores(app)
    private val auxiliary = AuxiliaryStores(app)

    val reading: ReadingStateStore = ReadingProgressRepository(
        files, stores.progress, stores.sessions, stores.statistics,
    )
    val bookmarks: BookmarkStore = BookmarkRepository(stores.bookmarks)
    val catalog: CatalogRepository = CatalogRepository(
        app, files, reading, stores.shelf, auxiliary.wordCounts, bookmarks,
    )
    val imports: BookImportStore = BookImportRepository(app, files)
    val collections: ReadingCollectionSource = ReadingCollectionRepository(stores.collections)
    val stats: ReadingStatisticsSource = ReadingStatsRepository(stores.statistics)
    val backup: ReadingBackupStore = ReadingBackupManager(
        app, files, ReadingBackupRepository(SharedPreferencesReadingStore(stores.access)),
        storeRoot = stores,
        auxiliaryRoot = auxiliary,
        onSettingsRestored = { SettingsRepository.get(app).refreshFromStore() },
    )
    val shelf: ShelfPreferencesStore = ShelfPreferencesRepository(ShelfPreferences(auxiliary.shelfView))

    /**
     * 启动时先处理全量恢复事务，再结算阅读会话日志。恢复日志可能停在书籍
     * 写入/偏好替换/回滚中间，必须先回到一致状态；处理失败时保留现场，
     * 不再让会话结算覆盖待恢复数据。
     */
    val startupRecovery: RestoreRecoveryResult? =
        (backup as? ReadingBackupManager)?.recoverPendingRestore()

    init {
        // 阅读页崩溃后可能没有恢复入口；启动时尽力结算遗留日志。
        if (startupRecovery?.needsAttention != true) {
            ReadingSessionRecovery.recover(stores.statistics, stores.sessions)
        }
    }

    /** 会话协调器共享统计/会话 Store，保证结算和备份恢复使用同一把事务锁。 */
    fun newReadingSession(book: String): ReaderSessionCoordinator =
        ReaderSessionCoordinator(book, stores.statistics, stores.sessions)
}
