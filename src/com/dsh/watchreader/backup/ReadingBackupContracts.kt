package com.dsh.watchreader.backup

import android.net.Uri

/**
 * 备份/恢复的稳定业务契约。
 *
 * 调用方（ViewModel、传书服务、启动恢复）只依赖这里的接口；具体实现位于 backup 包。
 * 接口按 9.3.1 任务书拆分，但共用同一套 ZIP 格式、恢复事务和锁：
 * 分类备份不是一个独立格式，而是 [FullBackupService] 在选择非全集时的同一流程。
 */
internal interface ReadingBackupStore :
    LegacyBackupService,
    FullBackupService,
    CategoryBackupService,
    RestoreRecoveryService

/** 直接把备份交给 Summer Link 发送时使用的扩展入口；测试替身可以只实现最小契约。 */
internal interface LinkBackupService {
    fun exportBackupForLink(
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): FullBackupExportResult
}

/** 旧版 JSON/CSV：只负责历史格式的导入导出，不参与新版 ZIP 事务。 */
internal interface LegacyBackupService {
    fun exportToDownload(): String
    fun exportJson(): String
    fun exportCsv(): String
    fun previewCurrent(): ReadingBackupPreview
    fun prepareRestore(uri: Uri): ReadingRestorePreparation
    fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult
    fun restoreText(json: String?): ReadingRestoreResult
}

/** 新版 ZIP：全量备份/恢复、清单生成与完整性验证的统一入口。 */
internal interface FullBackupService {
    fun previewBackup(
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): BackupContentPreview

    fun exportBackup(
        uri: Uri,
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): FullBackupExportResult

    fun exportBackupToDownloads(
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): FullBackupExportResult

    fun prepareAnyRestore(
        uri: Uri,
        onProgress: BackupProgressListener? = null,
    ): AnyRestorePreparation

    fun applyFullRestore(
        preparation: FullRestorePreparation,
        selection: BackupSelection,
        onProgress: BackupProgressListener? = null,
    ): FullRestoreResult

    fun discardFullRestore(preparation: FullRestorePreparation)
}

/**
 * 分类备份：书架/进度/时长/书签/设置共用同一个 ZIP 管线，这里只负责类别目录与
 * 建议文件名，避免为“分类”复制一套导出/恢复实现。
 */
internal interface CategoryBackupService {
    fun suggestedBackupName(selection: BackupSelection): String
    fun fullBackupCategories(): List<BackupCategory>
}

/** 恢复日志检查、中断恢复、回滚与状态报告。 */
internal interface RestoreRecoveryService {
    /** 启动时检查并处理上次被杀留下的恢复事务。 */
    fun recoverPendingRestore(): RestoreRecoveryResult
}

/**
 * 启动阶段只需要恢复能力；AppCompositionRoot 通过它调用，避免向下强转具体 Manager。
 */
internal fun interface PendingRestoreRecovery {
    fun recoverPendingRestore(): RestoreRecoveryResult
}
