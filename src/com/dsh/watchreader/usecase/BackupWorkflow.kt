package com.dsh.watchreader.usecase

import android.net.Uri
import com.dsh.watchreader.backup.AnyRestorePreparation
import com.dsh.watchreader.backup.BackupContentPreview
import com.dsh.watchreader.backup.BackupProgressListener
import com.dsh.watchreader.backup.BackupSelection
import com.dsh.watchreader.backup.FullBackupExportResult
import com.dsh.watchreader.backup.FullRestorePreparation
import com.dsh.watchreader.backup.FullRestoreResult
import com.dsh.watchreader.backup.LinkBackupService
import com.dsh.watchreader.backup.ReadingBackupException
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.backup.ReadingBackupStore
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.srbt.model.BtConstants
import java.io.File

/**
 * 备份/恢复执行流程的统一业务入口。
 *
 * ViewModel 只决定何时调用、如何展示状态；具体读写、校验、恢复事务和 Summer
 * Link 发送前检查都在这里完成。本类不持有界面状态，不依赖 Activity，便于替换
 * 存储实现和做主机测试。
 */
internal class BackupWorkflow(
    private val store: ReadingBackupStore,
    private val sendToLink: ((File) -> Unit)? = null,
) {
    fun suggestedBackupName(selection: BackupSelection): String =
        store.suggestedBackupName(selection)

    fun preview(selection: BackupSelection, onProgress: BackupProgressListener?): BackupContentPreview =
        store.previewBackup(selection, onProgress)

    fun export(uri: Uri, selection: BackupSelection, onProgress: BackupProgressListener?): FullBackupExportResult =
        store.exportBackup(uri, selection, onProgress)

    fun exportToDownloads(selection: BackupSelection, onProgress: BackupProgressListener?): FullBackupExportResult =
        store.exportBackupToDownloads(selection, onProgress)

    fun prepareAnyRestore(uri: Uri, onProgress: BackupProgressListener?): AnyRestorePreparation =
        store.prepareAnyRestore(uri, onProgress)

    fun applyFullRestore(
        preparation: FullRestorePreparation,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullRestoreResult = store.applyFullRestore(preparation, selection, onProgress)

    fun discardFullRestore(preparation: FullRestorePreparation) = store.discardFullRestore(preparation)

    /** 旧版兼容 JSON 导出与预览。 */
    fun exportToDownload(): String = store.exportToDownload()
    fun previewCurrent(): ReadingBackupPreview = store.previewCurrent()
    fun prepareRestore(uri: Uri): ReadingRestorePreparation = store.prepareRestore(uri)
    fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult = store.applyRestore(preparation)

    /**
     * 生成 Summer Link 备份并交给蓝牙发送队列。
     *
     * 文件大小、发送入口和发送异常统一在这里失败并清理未入队的缓存 ZIP；
     * 已入队后文件由蓝牙任务持有，调用方不应再删除。
     */
    fun exportToLink(selection: BackupSelection, onProgress: BackupProgressListener?): FullBackupExportResult {
        val service = store as? LinkBackupService ?: throw ReadingBackupException("当前构建不支持发送到 Summer Link")
        val result = service.exportBackupForLink(selection, onProgress)
        val path = result.filePath
        if (!result.ok || path.isNullOrBlank()) {
            val detail = result.message.ifBlank { "未生成备份文件" }
            throw ReadingBackupException("生成 Summer Link 备份失败：$detail")
        }
        if (result.sizeBytes > BtConstants.MAX_FILE_BYTES) {
            runCatching { File(path).delete() }
            throw ReadingBackupException(
                "无法发送到 Summer Link：备份超过蓝牙单文件 256 MiB 上限，请改用全量备份保存到文件",
            )
        }
        val sender = sendToLink
        if (sender == null) {
            runCatching { File(path).delete() }
            throw ReadingBackupException("无法发送到 Summer Link：当前构建没有 Summer Link 发送入口")
        }
        try {
            sender(File(path))
        } catch (error: Exception) {
            throw ReadingBackupException("无法发送到 Summer Link：${error.message ?: "发送失败"}")
        }
        return result
    }
}
