package com.dsh.watchreader.app

import android.content.Context
import com.dsh.watchreader.backup.PendingRestoreRecovery
import com.dsh.watchreader.backup.ReadingBackupManager
import com.dsh.watchreader.backup.ReadingBackupRepository
import com.dsh.watchreader.backup.ReadingBackupStore
import com.dsh.watchreader.backup.RestoreRecoveryResult
import com.dsh.watchreader.backup.SharedPreferencesReadingStore
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.preferences.AuxiliaryStores
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.reading.ReadingSessionRecovery
import com.dsh.watchreader.repository.ReaderRepository
import com.dsh.watchreader.repository.SettingsRepository
import com.dsh.watchreader.viewmodel.LibrarySnapshotCache

/**
 * 唯一的进程级依赖装配入口。
 *
 * 只在这里 new 具体实现：BookFiles / ReaderStores / ReaderRepository / ReadingBackupManager。
 * Repository 与 UI 只拿到接口，不再自己创建备份实现，也不向下强转。
 *
 * 启动顺序与 9.3.0 保持一致：
 * 1. 先处理上次未完成的恢复事务（可能在书籍写入/偏好替换/回滚中间）；
 * 2. 恢复需要人工处理时保留现场，不让阅读会话结算覆盖待恢复数据；
 * 3. 否则结算阅读页崩溃遗留的计时日志。
 */
internal class AppCompositionRoot(context: Context) {
    private val app = context.applicationContext
    private val files = BookFiles(app)
    private val stores = ReaderStores(app)
    private val auxiliary = AuxiliaryStores(app)

    private val backupManager: ReadingBackupManager = ReadingBackupManager(
        app = app,
        files = files,
        repository = ReadingBackupRepository(SharedPreferencesReadingStore(stores.access)),
        storeRoot = stores,
        auxiliaryRoot = auxiliary,
        onSettingsRestored = { SettingsRepository.get(app).refreshFromStore() },
    )

    private val recovery: PendingRestoreRecovery = backupManager

    val repository: ReaderRepository = ReaderRepository(
        app, files, stores, auxiliary, SettingsRepository.get(app),
    )
    val bookFiles: BookFileAccess get() = files
    val backup: ReadingBackupStore = backupManager
    val settings: SettingsRepository get() = SettingsRepository.get(app)

    /** 进程级书架快照；页面和页面 ViewModel 销毁后仍保留，供下次首屏使用。 */
    val libraryCache = LibrarySnapshotCache()

    /** 供 MainActivity 在首帧前提示；null 表示没有遗留事务。 */
    val startupRecovery: RestoreRecoveryResult? = recovery.recoverPendingRestore()

    init {
        if (startupRecovery?.needsAttention != true) {
            repository.prepareReadingStatistics()
            ReadingSessionRecovery.recover(stores.statistics, stores.sessions)
        }
    }
}
