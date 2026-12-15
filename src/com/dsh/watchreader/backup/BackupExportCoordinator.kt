package com.dsh.watchreader.backup

import android.net.Uri
import com.dsh.watchreader.diagnostics.AppLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 新版 ZIP 导出：快照 -> 临时 ZIP -> 复制/下载。
 *
 * 只负责导出侧；恢复、校验和事务在 [BackupRestoreCoordinator]、[BackupValidationService]
 * 与 [FullBackupTransaction] 中。导出失败不触碰用户数据。
 */
internal class BackupExportCoordinator(
    private val gate: BackupOperationGate,
    private val snapshotter: BackupSnapshotCoordinator,
    private val fileStore: FullBackupFileStore,
) {
    fun preview(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): BackupContentPreview = synchronized(gate.lock) {
        gate.begin("正在准备备份预览")
        try {
            gate.cleanupStaleTemps()
            gate.checkpointAndRecover()
            val snapshot = snapshotter.snapshot(selection, onProgress = onProgress)
            FullBackupImporter.previewExport(snapshot)
        } finally {
            gate.end()
        }
    }

    fun export(
        uri: Uri,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = synchronized(gate.lock) {
        gate.begin("正在备份")
        var temp: File? = null
        try {
            gate.cleanupStaleTemps()
            gate.checkpointAndRecover()
            val snapshot = snapshotter.snapshot(selection, onProgress = onProgress)
            temp = fileStore.createStagingFile()
            val exported = FullBackupExporter.export(
                snapshot = snapshot,
                target = temp,
                appVersion = fileStore.appVersion(),
                onProgress = onProgress,
            )
            val name = fileStore.displayName(uri)
            val copied = fileStore.copyToUri(exported.file, uri, onProgress)
            resultOf(exported.manifest, name, copied, location = name)
        } catch (error: Exception) {
            AppLog.w("Backup", "full export failed ${AppLog.errorClass(error)}")
            throw asBackupException(error, "备份失败")
        } finally {
            fileStore.delete(temp)
            gate.end()
        }
    }

    /** 生成备份后留在本机，由调用方交给 Summer Link 的蓝牙发送队列。 */
    fun exportForLink(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = synchronized(gate.lock) {
        gate.begin("正在备份到 Summer Link")
        var target: File? = null
        try {
            gate.cleanupStaleTemps()
            gate.checkpointAndRecover()
            val snapshot = snapshotter.snapshot(selection, onProgress = onProgress)
            val file = fileStore.createLinkOutboxFile(selection.ordered())
            target = file
            val exported = FullBackupExporter.export(
                snapshot = snapshot,
                target = file,
                appVersion = fileStore.appVersion(),
                onProgress = onProgress,
            )
            val name = file.name
            resultOf(
                exported.manifest,
                name,
                exported.file.length(),
                location = "Summer Link 待发送",
                filePath = exported.file.absolutePath,
            )
        } catch (error: Exception) {
            target?.delete()
            AppLog.w("Backup", "link export failed ${AppLog.errorClass(error)}")
            throw asBackupException(error, "生成 Summer Link 备份失败")
        } finally {
            gate.end()
        }
    }

    fun exportToDownloads(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = synchronized(gate.lock) {
        gate.begin("正在备份")
        var temp: File? = null
        try {
            gate.cleanupStaleTemps()
            gate.checkpointAndRecover()
            val snapshot = snapshotter.snapshot(selection, onProgress = onProgress)
            temp = fileStore.createStagingFile()
            val exported = FullBackupExporter.export(
                snapshot = snapshot,
                target = temp,
                appVersion = fileStore.appVersion(),
                onProgress = onProgress,
            )
            val name = fileStore.suggestedName(selection.ordered())
            val location = fileStore.writeToDownloads(exported.file, name, onProgress)
            resultOf(exported.manifest, name, exported.file.length(), location)
        } catch (error: Exception) {
            AppLog.w("Backup", "download export failed ${AppLog.errorClass(error)}")
            throw asBackupException(error, "备份失败")
        } finally {
            fileStore.delete(temp)
            gate.end()
        }
    }

    private fun resultOf(
        manifest: FullBackupManifest,
        name: String,
        size: Long,
        location: String,
        filePath: String? = null,
    ): FullBackupExportResult = FullBackupExportResult(
        ok = true,
        message = buildString {
            append("备份成功：")
            append(if (manifest.categories.size == BackupCategory.entries.size) "全量备份" else "单项备份")
            append(" · ")
            append(Label.time(manifest.createdAt))
            append(" · ")
            append(Label.bytes(size))
            append(" · 书籍 ")
            append(manifest.counts[BackupCategory.BOOKS] ?: 0)
            append(" 本")
        },
        fileName = name,
        createdAt = manifest.createdAt,
        sizeBytes = size,
        bookCount = manifest.counts[BackupCategory.BOOKS] ?: 0,
        counts = manifest.counts,
        location = location,
        filePath = filePath,
    )

    private fun asBackupException(error: Exception, fallback: String): ReadingBackupException =
        when (error) {
            is ReadingBackupException -> error
            else -> ReadingBackupException(
                error.message?.let { "$fallback：$it" } ?: fallback,
            )
        }

    private object Label {
        fun time(epochMs: Long): String = try {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
        } catch (_: Exception) {
            "时间未知"
        }

        fun bytes(size: Long): String = when {
            size >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", size / 1073741824.0)
            size >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", size / 1048576.0)
            size >= 1024L -> String.format(Locale.US, "%.1f KB", size / 1024.0)
            else -> "$size B"
        }
    }
}
