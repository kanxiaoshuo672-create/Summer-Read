package com.dsh.watchreader.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.backup.AnyRestorePreparation
import com.dsh.watchreader.backup.BackupCategory
import com.dsh.watchreader.backup.BackupContentPreview
import com.dsh.watchreader.backup.BackupProgress
import com.dsh.watchreader.backup.BackupSelection
import com.dsh.watchreader.backup.FullRestorePreparation
import com.dsh.watchreader.backup.FullRestorePreview
import com.dsh.watchreader.backup.FullRestoreResult
import com.dsh.watchreader.backup.ReadingBackupException
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.repository.ReadingBackupStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun restoreFailureDetail(result: ReadingRestoreResult): String =
    if (result.rollbackFailed) "写入和回滚均未确认，请立即用备份重新恢复"
    else "校验或写入失败，本机数据已回滚"

internal fun fullRestoreFailureDetail(result: FullRestoreResult): String =
    if (result.rollbackFailed) "写入和回滚均未确认，请立即用备份重新恢复"
    else "校验或写入失败，本机数据已回滚"

internal class BackupViewModel(private val backup: ReadingBackupStore) : ViewModel() {
    enum class Phase { IDLE, SELECT, REVIEW_BACKUP, PREVIEW, CONFIRM, DONE, ERROR }

    data class State(
        val busy: Boolean = false,
        val phase: Phase = Phase.IDLE,
        val message: String = "备份书架、时长、书签、进度和设置",
        val details: List<String> = emptyList(),
        val error: Boolean = false,
        val canConfirm: Boolean = false,
        val selection: Set<BackupCategory> = BackupCategory.entries.toSet(),
        val available: Set<BackupCategory> = BackupCategory.entries.toSet(),
        val preview: BackupContentPreview? = null,
        val restorePreview: FullRestorePreview? = null,
        val progress: BackupProgress? = null,
        val legacy: Boolean = false,
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var prepared: ReadingRestorePreparation? = null
    private var preparedFull: FullRestorePreparation? = null
    private var lastProgress: BackupProgress? = null

    // -------------------------------------------------------------- 新界面动作

    fun openFullBackup() {
        if (busy()) return
        previewSelection(BackupSelection.all())
    }

    fun openSelection() {
        if (busy()) return
        prepared = null
        discardFull()
        mutableState.value = State(
            phase = Phase.SELECT,
            message = "选择要备份的类别",
            selection = BackupCategory.entries.toSet(),
        )
    }

    fun toggleCategory(category: BackupCategory) {
        if (busy()) return
        val current = mutableState.value
        val next = when (current.phase) {
            Phase.SELECT -> {
                if (category !in current.selection && category !in current.available) return
                if (category in current.selection) current.selection - category else current.selection + category
            }
            Phase.CONFIRM -> {
                if (category !in current.available) return
                if (category in current.selection) current.selection - category else current.selection + category
            }
            else -> return
        }
        mutableState.value = current.copy(selection = next, error = false)
    }

    fun selectAll() {
        val current = mutableState.value
        if (busy()) return
        if (current.phase == Phase.SELECT) {
            mutableState.value = current.copy(selection = current.available, error = false)
        } else if (current.phase == Phase.CONFIRM) {
            mutableState.value = current.copy(selection = current.available, error = false)
        }
    }

    fun clearSelection() {
        val current = mutableState.value
        if (busy()) return
        if (current.phase == Phase.SELECT || current.phase == Phase.CONFIRM) {
            mutableState.value = current.copy(selection = emptySet(), error = false)
        }
    }

    fun reviewSelection() {
        if (busy()) return
        val current = mutableState.value
        if (current.selection.isEmpty()) {
            mutableState.value = current.copy(message = "请至少选择一个备份类别", error = true)
            return
        }
        previewSelection(BackupSelection.of(current.selection))
    }

    fun previewAll() {
        if (busy()) return
        previewSelection(BackupSelection.all())
    }

    private fun previewSelection(selection: BackupSelection) {
        if (busy()) return
        lastProgress = null
        discardFull()
        prepared = null
        mutableState.value = State(
            busy = true,
            phase = Phase.REVIEW_BACKUP,
            message = "正在统计备份内容…",
            selection = selection.categories,
        )
        viewModelScope.launch {
            try {
                val preview = withContext(Dispatchers.IO) {
                    backup.previewBackup(selection) { progress -> publishProgress(progress) }
                }
                mutableState.value = State(
                    phase = Phase.REVIEW_BACKUP,
                    message = "本次备份预览",
                    details = backupPreviewLines(preview),
                    preview = preview,
                    selection = selection.categories,
                )
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "备份预览失败")
            }
        }
    }

    /** SAF 选择目标后开始导出。 */
    fun exportSelected(uri: Uri) {
        if (busy()) return
        lastProgress = null
        val current = mutableState.value
        val selection = BackupSelection.of(current.selection)
        if (selection.isEmpty) {
            mutableState.value = current.copy(message = "请至少选择一个备份类别", error = true)
            return
        }
        mutableState.value = current.copy(
            busy = true,
            phase = Phase.REVIEW_BACKUP,
            message = "正在打包并校验备份…",
            error = false,
            progress = null,
        )
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    backup.exportBackup(uri, selection) { progress -> publishProgress(progress) }
                }
                mutableState.value = if (result.ok) {
                    State(
                        phase = Phase.DONE,
                        message = result.message,
                        details = exportLines(result),
                    )
                } else {
                    State(
                        phase = Phase.ERROR,
                        message = result.message,
                        details = result.warnings,
                        error = true,
                    )
                }
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "备份失败")
            }
        }
    }

    fun exportSelectedToDownloads() {
        if (busy()) return
        lastProgress = null
        val current = mutableState.value
        val selection = BackupSelection.of(current.selection)
        if (selection.isEmpty) {
            mutableState.value = current.copy(message = "请至少选择一个备份类别", error = true)
            return
        }
        mutableState.value = current.copy(
            busy = true,
            phase = Phase.REVIEW_BACKUP,
            message = "正在保存到下载目录…",
            error = false,
            progress = null,
        )
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    backup.exportBackupToDownloads(selection) { progress -> publishProgress(progress) }
                }
                mutableState.value = State(
                    phase = Phase.DONE,
                    message = result.message,
                    details = exportLines(result),
                )
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "备份失败")
            }
        }
    }

    fun suggestedBackupName(): String =
        backup.suggestedBackupName(BackupSelection.of(mutableState.value.selection))

    /** 从 SAF 选择文件后读取并校验，展示恢复预览；此时不写任何用户数据。 */
    fun restoreFrom(uri: Uri) {
        if (busy()) return
        lastProgress = null
        discardFull()
        prepared = null
        mutableState.value = State(
            busy = true,
            phase = Phase.CONFIRM,
            message = "正在读取并校验备份…",
        )
        viewModelScope.launch {
            try {
                val preparation = withContext(Dispatchers.IO) {
                    backup.prepareAnyRestore(uri) { progress -> publishProgress(progress) }
                }
                when (preparation) {
                    is AnyRestorePreparation.Full -> {
                        preparedFull = preparation.preparation
                        mutableState.value = State(
                            phase = Phase.CONFIRM,
                            message = "确认恢复？只修改勾选的类别",
                            details = restorePreviewLines(preparation.preparation.preview),
                            canConfirm = true,
                            selection = preparation.preparation.preview.availableCategories.toSet(),
                            available = preparation.preparation.preview.availableCategories.toSet(),
                            restorePreview = preparation.preparation.preview,
                        )
                    }
                    is AnyRestorePreparation.Legacy -> {
                        prepared = preparation.preparation
                        mutableState.value = State(
                            phase = Phase.CONFIRM,
                            message = "旧版阅读数据备份",
                            details = previewLines(preparation.preparation.preview),
                            canConfirm = true,
                            legacy = true,
                            selection = setOf(BackupCategory.READING_STATS, BackupCategory.READING_PROGRESS),
                            available = setOf(BackupCategory.READING_STATS, BackupCategory.READING_PROGRESS),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "备份校验失败")
            }
        }
    }

    /** 新版 ZIP 恢复；旧版 JSON 仍走 [confirmRestore] 的原有语义。 */
    fun confirmFullRestore() {
        val preparation = preparedFull ?: return
        val current = mutableState.value
        if (busy()) return
        if (current.selection.isEmpty()) {
            mutableState.value = current.copy(message = "请至少选择一个恢复类别", error = true)
            return
        }
        val selection = BackupSelection.of(current.selection)
        mutableState.value = current.copy(
            busy = true,
            phase = Phase.CONFIRM,
            message = "正在恢复，请勿关闭…",
            canConfirm = false,
        )
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    backup.applyFullRestore(preparation, selection) { progress -> publishProgress(progress) }
                }
                preparedFull = null
                mutableState.value = if (result.ok) {
                    State(
                        phase = Phase.DONE,
                        message = result.message,
                        details = restoreResultLines(result),
                    )
                } else {
                    State(
                        phase = Phase.ERROR,
                        message = result.message,
                        details = listOf(fullRestoreFailureDetail(result)) + result.warnings,
                        error = true,
                    )
                }
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                preparedFull = null
                failure(error, "恢复失败")
            }
        }
    }

    fun cancel() {
        if (busy()) return
        prepared = null
        discardFull()
        idle()
    }

    // -------------------------------------------------------------- 旧版兼容入口

    fun message(text: String) {
        prepared = null
        preparedFull?.let { backup.discardFullRestore(it) }
        preparedFull = null
        mutableState.value = State(message = text, error = true)
    }

    /** 非错误提示，例如“请选择备份文件”。 */
    fun status(text: String) {
        mutableState.value = State(phase = Phase.IDLE, message = text)
    }

    fun export() {
        if (busy()) return
        mutableState.value = State(busy = true, message = "正在保存当前阅读会话并导出…")
        viewModelScope.launch {
            try {
                val path = withContext(Dispatchers.IO) { backup.exportToDownload() }
                mutableState.value = State(
                    phase = Phase.DONE,
                    message = "已导出到 $path",
                    details = listOf("文件包含阅读进度、每本书时长、每日统计、每日明细和累计时长"),
                )
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "导出失败")
            }
        }
    }

    fun preview() {
        if (busy()) return
        mutableState.value = State(busy = true, message = "正在读取本机阅读数据…")
        viewModelScope.launch {
            try {
                val preview = withContext(Dispatchers.IO) { backup.previewCurrent() }
                mutableState.value = State(
                    phase = Phase.PREVIEW,
                    message = "本次备份预览",
                    details = previewLines(preview),
                )
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "预览失败")
            }
        }
    }

    fun restore(uri: Uri) {
        if (busy()) return
        prepared = null
        mutableState.value = State(busy = true, message = "正在校验备份文件…")
        viewModelScope.launch {
            try {
                val preparation = withContext(Dispatchers.IO) { backup.prepareRestore(uri) }
                prepared = preparation
                mutableState.value = State(
                    phase = Phase.CONFIRM,
                    message = "确认恢复？将覆盖本机阅读数据",
                    details = previewLines(preparation.preview),
                    canConfirm = true,
                    legacy = preparation.preview.isLegacy,
                )
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "备份校验失败")
            }
        }
    }

    fun confirmRestore() {
        val preparation = prepared ?: return
        if (busy()) return
        mutableState.value = State(
            busy = true,
            phase = Phase.CONFIRM,
            message = "正在恢复，请勿关闭…",
            details = previewLines(preparation.preview),
            canConfirm = false,
            legacy = preparation.preview.isLegacy,
        )
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { backup.applyRestore(preparation) }
                prepared = null
                mutableState.value = if (result.ok) {
                    State(
                        phase = Phase.DONE,
                        message = result.message,
                        details = listOf(
                            if (result.legacy) "已替换全部阅读时长，阅读进度保持不变"
                            else "本机阅读进度和统计数据已整体替换",
                        ),
                    )
                } else {
                    State(
                        phase = Phase.ERROR,
                        message = result.message,
                        details = listOf(restoreFailureDetail(result)),
                        error = true,
                    )
                }
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                prepared = null
                failure(error, "恢复失败")
            }
        }
    }

    // -------------------------------------------------------------- 内部工具

    private fun busy(): Boolean = mutableState.value.busy

    private fun idle() {
        lastProgress = null
        discardFull()
        prepared = null
        mutableState.value = State()
    }

    private fun discardFull() {
        preparedFull?.let { backup.discardFullRestore(it) }
        preparedFull = null
    }

    private fun failure(error: Exception, fallback: String) {
        lastProgress = null
        prepared = null
        discardFull()
        val message = if (error is ReadingBackupException) {
            error.message ?: fallback
        } else {
            error.message?.let { "$fallback：$it" } ?: fallback
        }
        mutableState.value = State(phase = Phase.ERROR, message = message, error = true)
    }

    private fun publishProgress(progress: BackupProgress) {
        val current = mutableState.value
        if (!current.busy) return
        val last = lastProgress
        if (last != null && last.stage == progress.stage && last.done == progress.done &&
            progress.bytesTotal == last.bytesTotal &&
            progress.bytesDone - last.bytesDone < 256L * 1024L
        ) {
            return
        }
        lastProgress = progress
        val label = buildString {
            append(progress.stage)
            if (progress.total > 0) append(" ${progress.done}/${progress.total}")
            if (progress.bytesTotal > 0) append(" · ${formatBytes(progress.bytesDone)}/${formatBytes(progress.bytesTotal)}")
            if (progress.label.isNotBlank()) append(" · ${progress.label}")
        }
        mutableState.value = current.copy(message = label, progress = progress)
    }

    private fun backupPreviewLines(preview: BackupContentPreview): List<String> {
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

    private fun restorePreviewLines(preview: FullRestorePreview): List<String> {
        val lines = ArrayList<String>()
        lines.add("${preview.fileName} · ${formatTime(preview.createdAt)}")
        lines.add("格式 v${preview.formatVersion} · 应用 ${preview.appVersion.ifBlank { "未知" }}")
        for (category in preview.availableCategories) {
            lines.add("${category.title} ${preview.counts[category] ?: 0}")
        }
        lines.add("书籍 ${preview.bookCount} · 匹配 ${preview.matchedBooks} · 缺失 ${preview.missingBooks} · 冲突 ${preview.conflictBooks}")
        lines.add("书签 ${preview.bookmarkCount} · 进度 ${preview.progressCount} · 时长记录 ${preview.readingRecordCount} · 设置 ${preview.settingCount}")
        if (preview.pendingBookmarks + preview.pendingProgress > 0) {
            lines.add("待匹配：书签 ${preview.pendingBookmarks} · 进度 ${preview.pendingProgress}")
        }
        lines.addAll(preview.warnings.take(3))
        return lines
    }

    private fun exportLines(result: com.dsh.watchreader.backup.FullBackupExportResult): List<String> {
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

    private fun restoreResultLines(result: FullRestoreResult): List<String> {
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

    private fun previewLines(preview: ReadingBackupPreview): List<String> {
        val lines = ArrayList<String>()
        if (preview.isLegacy) {
            lines.add("旧版 v1 · 仅阅读时长 · ${formatTime(preview.exportedAt)}")
            lines.add("书 ${preview.bookCount} · ${preview.dayCount} 天 · 累计 ${com.dsh.watchreader.ReadingDuration.duration(preview.totalSeconds)}")
            lines.add("只恢复时长，本机阅读进度不变")
            return lines
        }
        lines.add("v${preview.format} · ${formatTime(preview.exportedAt)} · ${preview.backupId?.take(8) ?: "无 ID"}")
        lines.add("书 ${preview.bookCount} · 进度 ${preview.progressCount} · ${preview.dayCount} 天 · ${com.dsh.watchreader.ReadingDuration.duration(preview.totalSeconds)}")
        if (preview.dayBookCount > 0) lines.add("每日明细 ${preview.dayBookCount} 条")
        val match = StringBuilder("匹配 ${preview.matched} · 缺失 ${preview.missing} · 不符 ${preview.mismatch}")
        if (preview.pendingCount > 0) match.append(" · 待恢复 ${preview.pendingCount}")
        if (preview.localOnly > 0) match.append(" · 清 ${preview.localOnly} 本独有")
        lines.add(match.toString())
        return lines
    }

    private fun formatTime(epochMs: Long): String {
        if (epochMs <= 0) return "时间未知"
        return try {
            SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(epochMs))
        } catch (_: Exception) {
            "时间未知"
        }
    }

    private fun formatBytes(size: Long): String = when {
        size >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", size / 1073741824.0)
        size >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", size / 1048576.0)
        size >= 1024L -> String.format(Locale.US, "%.1f KB", size / 1024.0)
        else -> "$size B"
    }

    override fun onCleared() {
        discardFull()
        super.onCleared()
    }
}
