package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.ReadingDuration
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.backup.BackupCategory
import com.dsh.watchreader.backup.BackupContentPreview
import com.dsh.watchreader.backup.BackupProgress
import com.dsh.watchreader.backup.FullBackupExportResult
import com.dsh.watchreader.backup.FullRestorePreview
import com.dsh.watchreader.backup.FullRestoreResult
import com.dsh.watchreader.backup.ReadingBackupPreview
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份/恢复结果的展示文本。
 *
 * 只做“模型 → 界面文案”的转换，不持有状态、不访问数据源；ViewModel 只负责
 * 决定何时展示，业务结果仍来自 backup 层。
 */
internal object BackupResultFormatter {
    fun backupPreview(preview: BackupContentPreview): List<String> {
        val lines = ArrayList<String>()
        lines.add("${formatTime(preview.createdAt)} · ${preview.categories.size} 类")
        for (category in preview.categories) {
            lines.add("${category.title} ${preview.counts[category] ?: 0}")
        }
        lines.add("书籍 ${preview.bookCount} 本 · ${formatBytes(preview.bookBytes)}")
        lines.add("预计数据 ${formatBytes(preview.dataBytesEstimate)}")
        lines.addAll(preview.warnings.take(2))
        return lines
    }

    fun restorePreview(preview: FullRestorePreview): List<String> {
        val lines = ArrayList<String>()
        lines.add("${preview.fileName} · ${formatTime(preview.createdAt)}")
        lines.add("格式 v${preview.formatVersion} · 应用 ${preview.appVersion.ifBlank { "未知" }}")
        for (category in preview.availableCategories) {
            lines.add("${category.title} ${preview.counts[category] ?: 0}")
        }
        lines.add(
            "书籍 ${preview.bookCount} · 匹配 ${preview.matchedBooks} · 缺失 ${preview.missingBooks}" +
                " · 冲突 ${preview.conflictBooks}",
        )
        lines.add(
            "书签 ${preview.bookmarkCount} · 进度 ${preview.progressCount}" +
                " · 时长记录 ${preview.readingRecordCount} · 设置 ${preview.settingCount}",
        )
        if (preview.pendingBookmarks + preview.pendingProgress > 0) {
            lines.add("待匹配：书签 ${preview.pendingBookmarks} · 进度 ${preview.pendingProgress}")
        }
        lines.addAll(preview.warnings.take(3))
        return lines
    }

    fun export(result: FullBackupExportResult): List<String> {
        val lines = ArrayList<String>()
        lines.add("文件：${result.fileName ?: "未知"}")
        lines.add("时间：${formatTime(result.createdAt)} · 大小：${formatBytes(result.sizeBytes)}")
        val counts = BackupCategory.entries.mapNotNull { category ->
            result.counts[category]?.let { "${category.shortTitle} $it" }
        }
        if (counts.isNotEmpty()) lines.add(counts.joinToString(" · "))
        lines.add("位置：${result.location ?: "未知"}")
        lines.addAll(result.warnings.take(2))
        return lines
    }

    fun restoreResult(result: FullRestoreResult): List<String> {
        val lines = ArrayList<String>()
        val counts = result.categories.mapNotNull { category ->
            result.counts[category]?.let { "${category.shortTitle} $it" }
        }
        if (counts.isNotEmpty()) lines.add(counts.joinToString(" · "))
        lines.add("书籍写入 ${result.restoredBooks} · 书签 ${result.restoredBookmarks} · 进度 ${result.restoredProgress}")
        if (result.skippedConflicts + result.skippedInvalid > 0) {
            lines.add("跳过冲突 ${result.skippedConflicts} · 跳过无效 ${result.skippedInvalid}")
        }
        if (result.pendingBookmarks + result.pendingProgress > 0) {
            lines.add("待匹配：书签 ${result.pendingBookmarks} · 进度 ${result.pendingProgress}")
        }
        lines.addAll(result.warnings.take(2))
        return lines
    }

    /** 旧版 v1/v2 JSON 备份的预览文案。 */
    fun legacyPreview(preview: ReadingBackupPreview): List<String> {
        val lines = ArrayList<String>()
        if (preview.isLegacy) {
            lines.add("旧版 v1 · 仅阅读时长 · ${formatTime(preview.exportedAt)}")
            lines.add(
                "书 ${preview.bookCount} · ${preview.dayCount} 天" +
                    " · 累计 ${ReadingDuration.duration(preview.totalSeconds)}",
            )
            lines.add("只恢复时长，本机阅读进度不变")
            return lines
        }
        lines.add("v${preview.format} · ${formatTime(preview.exportedAt)} · ${preview.backupId?.take(8) ?: "无 ID"}")
        lines.add(
            "书 ${preview.bookCount} · 进度 ${preview.progressCount} · ${preview.dayCount} 天" +
                " · ${ReadingDuration.duration(preview.totalSeconds)}",
        )
        if (preview.dayBookCount > 0) lines.add("每日明细 ${preview.dayBookCount} 条")
        val match = StringBuilder("匹配 ${preview.matched} · 缺失 ${preview.missing} · 不符 ${preview.mismatch}")
        if (preview.pendingCount > 0) match.append(" · 待恢复 ${preview.pendingCount}")
        if (preview.localOnly > 0) match.append(" · 清 ${preview.localOnly} 本独有")
        lines.add(match.toString())
        return lines
    }

    fun progressLabel(progress: BackupProgress): String = buildString {
        append(progress.stage)
        if (progress.total > 0) append(" ${progress.done}/${progress.total}")
        if (progress.bytesTotal > 0) {
            append(" · ${formatBytes(progress.bytesDone)}/${formatBytes(progress.bytesTotal)}")
        }
        if (progress.label.isNotBlank()) append(" · ${progress.label}")
    }

    fun restoreFailureDetail(result: com.dsh.watchreader.backup.ReadingRestoreResult): String =
        if (result.rollbackFailed) "写入和回滚均未确认，请立即用备份重新恢复"
        else "校验或写入失败，本机数据已回滚"

    fun fullRestoreFailureDetail(result: FullRestoreResult): String =
        if (result.rollbackFailed) "写入和回滚均未确认，请立即用备份重新恢复"
        else "校验或写入失败，本机数据已回滚"

    fun formatTime(epochMs: Long): String {
        if (epochMs <= 0) return "时间未知"
        return try {
            SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(epochMs))
        } catch (_: Exception) {
            "时间未知"
        }
    }

    fun formatBytes(size: Long): String = when {
        size >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", size / 1073741824.0)
        size >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", size / 1048576.0)
        size >= 1024L -> String.format(Locale.US, "%.1f KB", size / 1024.0)
        else -> "$size B"
    }
}
