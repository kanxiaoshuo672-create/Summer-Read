package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.backup.FullBackupExportResult
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
import com.dsh.watchreader.backup.LinkBackupService
import com.dsh.watchreader.backup.ReadingBackupException
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.backup.ReadingBackupStore
import com.dsh.srbt.model.BtConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File

internal fun restoreFailureDetail(result: ReadingRestoreResult): String =
    BackupResultFormatter.restoreFailureDetail(result)

internal fun fullRestoreFailureDetail(result: FullRestoreResult): String =
    BackupResultFormatter.fullRestoreFailureDetail(result)

internal class BackupViewModel(
    private val backup: ReadingBackupStore,
    /** 生成 Summer Link 备份后的发送动作；默认不发送，测试和旧构建可省略。 */
    private val sendToLink: ((File) -> Unit)? = null,
) : ViewModel() {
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
        /** 恢复已成功写入，书架缓存必须整体失效。 */
        val restored: Boolean = false,
        /** 本次导出已交给 Summer Link 的蓝牙队列。 */
        val linkQueued: Boolean = false,
        /** 当前选择 / 预览流程的目标是 Summer Link，而不是本地文件。 */
        val linkTarget: Boolean = false,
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

    /** 备份到 Summer Link：先选类别（默认全选），预览后再发送。 */
    fun openLinkSelection() {
        if (busy()) return
        prepared = null
        discardFull()
        mutableState.value = State(
            phase = Phase.SELECT,
            message = "选择要发送到 Summer Link 的备份类别",
            selection = BackupCategory.entries.toSet(),
            linkTarget = true,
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
        previewSelection(BackupSelection.of(current.selection), current.linkTarget)
    }

    fun previewAll() {
        if (busy()) return
        previewSelection(BackupSelection.all())
    }

    private fun previewSelection(selection: BackupSelection, linkTarget: Boolean = false) {
        if (busy()) return
        lastProgress = null
        discardFull()
        prepared = null
        mutableState.value = State(
            busy = true,
            phase = Phase.REVIEW_BACKUP,
            message = "正在统计备份内容…",
            selection = selection.categories,
            linkTarget = linkTarget,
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
                    linkTarget = linkTarget,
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

    /**
     * 一键生成当前全部备份数据，并交给 Summer Link 的蓝牙发送队列。
     * 文件仍留在本机缓存，传输重试时继续读取同一份 ZIP。
     */
    fun exportAllForLink() {
        if (busy()) return
        exportToLink(BackupSelection.all())
    }

    /** 按当前勾选的类别生成备份并发送到 Summer Link。 */
    fun exportSelectedForLink() {
        if (busy()) return
        val selection = BackupSelection.of(mutableState.value.selection)
        if (selection.isEmpty) {
            val current = mutableState.value
            mutableState.value = current.copy(message = "请至少选择一个备份类别", error = true)
            return
        }
        exportToLink(selection)
    }

    private fun exportToLink(selection: BackupSelection) {
        if (busy()) return
        val service = backup as? LinkBackupService
        if (service == null) {
            mutableState.value = State(phase = Phase.ERROR, message = "当前构建不支持发送到 Summer Link", error = true)
            return
        }
        lastProgress = null
        mutableState.value = State(
            busy = true,
            phase = Phase.REVIEW_BACKUP,
            message = "正在生成 Summer Link 备份…",
            selection = selection.categories,
            linkTarget = true,
        )
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    service.exportBackupForLink(selection) { progress -> publishProgress(progress) }
                }
                val path = result.filePath
                if (!result.ok || path.isNullOrBlank()) {
                    failure(IllegalStateException(result.message), "生成 Summer Link 备份失败")
                    return@launch
                }
                if (result.sizeBytes > BtConstants.MAX_FILE_BYTES) {
                    runCatching { File(path).delete() }
                    failure(
                        IllegalStateException("备份超过蓝牙单文件 256 MiB 上限，请改用全量备份保存到文件"),
                        "无法发送到 Summer Link",
                    )
                    return@launch
                }
                val sender = sendToLink
                if (sender == null) {
                    runCatching { File(path).delete() }
                    failure(IllegalStateException("当前构建没有 Summer Link 发送入口"), "无法发送到 Summer Link")
                    return@launch
                }
                try {
                    sender(File(path))
                } catch (error: Exception) {
                    failure(error, "无法发送到 Summer Link")
                    return@launch
                }
                val includesStats = BackupCategory.READING_STATS in selection.categories
                mutableState.value = State(
                    phase = Phase.DONE,
                    message = "已交给 Summer Link",
                    details = listOf(
                        result.message,
                        "在 蓝牙传书 → 传输任务 查看进度；未连接请先连接手机",
                        if (includesStats) "手机端会保存这份备份并显示阅读记录"
                        else "手机端会保存这份备份；本次未包含阅读时长",
                    ),
                    linkTarget = true,
                    linkQueued = true,
                )
            } catch (cancelled: CancellationException) {
                idle()
                throw cancelled
            } catch (error: Exception) {
                failure(error, "生成 Summer Link 备份失败")
            }
        }
    }

    fun suggestedBackupName(): String =
        backup.suggestedBackupName(BackupSelection.of(mutableState.value.selection))

    /** 从 SAF 选择文件后读取并校验，展示恢复预览；此时不写任何用户数据。 */
    fun restoreFrom(uri: Uri) {
        restoreFromSource {
            backup.prepareAnyRestore(uri) { progress -> publishProgress(progress) }
        }
    }

    /** 与 [restoreFrom] 相同，但把“取准备结果”抽出来，便于取消语义的主机测试。 */
    internal fun restoreFromSource(prepare: () -> AnyRestorePreparation) {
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
            var obtained: AnyRestorePreparation? = null
            try {
                val preparation = withContext(Dispatchers.IO) {
                    prepare().also { obtained = it }
                }
                when (preparation) {
                    is AnyRestorePreparation.Full -> {
                        preparedFull = preparation.preparation
                        obtained = null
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
                        obtained = null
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
                discardObtained(obtained)
                idle()
                throw cancelled
            } catch (error: Exception) {
                discardObtained(obtained)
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
                        restored = true,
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
                        restored = true,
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

    /**
     * 读取/校验任务在返回后被取消时，准备结果还停在局部变量里，没进入
     * preparedFull。全量恢复此时已经持有 gate.restoreReserved 和临时 ZIP，
     * 必须显式释放，否则后续备份会一直被“已有恢复预览待确认”挡住。
     */
    private fun discardObtained(preparation: AnyRestorePreparation?) {
        when (preparation) {
            is AnyRestorePreparation.Full -> backup.discardFullRestore(preparation.preparation)
            is AnyRestorePreparation.Legacy -> Unit
            null -> Unit
        }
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
        mutableState.value = current.copy(
            message = BackupResultFormatter.progressLabel(progress),
            progress = progress,
        )
    }

    private fun backupPreviewLines(preview: BackupContentPreview): List<String> =
        BackupResultFormatter.backupPreview(preview)

    private fun restorePreviewLines(preview: FullRestorePreview): List<String> =
        BackupResultFormatter.restorePreview(preview)

    private fun exportLines(result: com.dsh.watchreader.backup.FullBackupExportResult): List<String> =
        BackupResultFormatter.export(result)

    private fun restoreResultLines(result: FullRestoreResult): List<String> =
        BackupResultFormatter.restoreResult(result)

    private fun previewLines(preview: ReadingBackupPreview): List<String> =
        BackupResultFormatter.legacyPreview(preview)

    override fun onCleared() {
        discardFull()
        super.onCleared()
    }
}
