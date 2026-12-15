package com.dsh.watchreader.backup

import android.content.Context
import android.net.Uri
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.AuxiliaryStores
import com.dsh.watchreader.data.preferences.ReaderStores
import java.io.File

/**
 * 阅读数据备份/恢复的统一门面。
 *
 * 9.3.1 起不再在同一个类里实现旧版 JSON、ZIP 导出、恢复事务和启动恢复：
 * - 旧版格式：[LegacyBackupCoordinator]
 * - ZIP 导出：[BackupExportCoordinator]
 * - ZIP 恢复导入：[BackupRestoreCoordinator]
 * - 校验与计划：[BackupValidationService]
 * - 恢复事务：[FullBackupTransaction] / [RestoreJournalRecovery]
 * - 锁与检查点：[BackupOperationGate]
 *
 * 本类只做委托，保持 [ReadingBackupStore] 对外行为、锁语义和恢复顺序不变。
 */
internal class ReadingBackupManager(
    app: Context,
    files: BookFileAccess,
    repository: ReadingBackupRepository,
    storeRoot: ReaderStores? = null,
    auxiliaryRoot: AuxiliaryStores? = null,
    onSettingsRestored: () -> Unit = {},
) : ReadingBackupStore, LinkBackupService, PendingRestoreRecovery {
    private val stores: ReaderStores = storeRoot ?: ReaderStores(app)
    private val auxiliary: AuxiliaryStores = auxiliaryRoot ?: AuxiliaryStores(app)
    private val readerStore: ReadingKeyValueStore = SharedPreferencesReadingStore(stores.access)
    private val shelfViewStore: ReadingKeyValueStore = SharedPreferencesReadingStore(auxiliary.shelfView)
    private val shelfPreferences = ShelfPreferences(auxiliary.shelfView)
    private val fileStore = ReadingBackupFileStore(app)
    private val fullFileStore = FullBackupFileStore(app)
    private val snapshotter = BackupSnapshotCoordinator(
        readerStore, shelfViewStore, files, stores.settings,
    )
    private val journalStore = RestoreJournalStore(File(app.filesDir, "restore-journal"))
    private val transaction = FullBackupTransaction(
        readerStore, shelfViewStore, files, stores, shelfPreferences, journalStore, onSettingsRestored,
    )
    private val gate = BackupOperationGate(
        journalStore = journalStore,
        readerStore = readerStore,
        shelfViewStore = shelfViewStore,
        files = files,
        statistics = stores.statistics,
        sessions = stores.sessions,
        onSettingsRestored = onSettingsRestored,
    )
    private val validation = BackupValidationService(files, repository, fileStore)
    private val legacy = LegacyBackupCoordinator(files, repository, gate, validation, fileStore)
    private val export = BackupExportCoordinator(gate, snapshotter, fullFileStore)
    private val restore = BackupRestoreCoordinator(
        gate = gate,
        fileStore = fullFileStore,
        transaction = transaction,
        validation = validation,
        statistics = stores.statistics,
        sessions = stores.sessions,
        onSettingsRestored = onSettingsRestored,
    )

    // ---------------------------------------------------------------- 旧版入口

    override fun exportToDownload(): String = legacy.exportToDownload()
    override fun exportJson(): String = legacy.exportJson()
    override fun exportCsv(): String = legacy.exportCsv()
    override fun previewCurrent(): ReadingBackupPreview = legacy.previewCurrent()
    override fun prepareRestore(uri: Uri): ReadingRestorePreparation = legacy.prepareRestore(uri)
    override fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult =
        legacy.applyRestore(preparation)
    override fun restoreText(json: String?): ReadingRestoreResult = legacy.restoreText(json)

    // ------------------------------------------------------------ 新版全量备份

    override fun fullBackupCategories(): List<BackupCategory> = BackupCategory.entries

    override fun suggestedBackupName(selection: BackupSelection): String {
        val ordered = selection.ordered().ifEmpty { BackupCategory.entries }
        return fullFileStore.suggestedName(ordered)
    }

    override fun previewBackup(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): BackupContentPreview = export.preview(selection, onProgress)

    override fun exportBackup(
        uri: Uri,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = export.export(uri, selection, onProgress)

    override fun exportBackupToDownloads(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = export.exportToDownloads(selection, onProgress)

    override fun exportBackupForLink(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = export.exportForLink(selection, onProgress)

    // ------------------------------------------------------------ 新版恢复

    override fun prepareAnyRestore(
        uri: Uri,
        onProgress: BackupProgressListener?,
    ): AnyRestorePreparation = restore.prepare(uri, onProgress)

    override fun applyFullRestore(
        preparation: FullRestorePreparation,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullRestoreResult = restore.apply(preparation, selection, onProgress)

    override fun discardFullRestore(preparation: FullRestorePreparation) = restore.discard(preparation)

    // -------------------------------------------------------- 启动事务恢复

    override fun recoverPendingRestore(): RestoreRecoveryResult = synchronized(gate.lock) {
        gate.recoverPendingLocked()
    }
}
