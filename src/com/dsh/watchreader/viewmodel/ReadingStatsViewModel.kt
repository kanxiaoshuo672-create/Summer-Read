package com.dsh.watchreader.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.dsh.watchreader.backup.ReadingBackupException
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingBackupStore
import com.dsh.watchreader.repository.ReadingStatisticsStore
import com.dsh.watchreader.repository.ShelfBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class ReadingStatsViewModel(
    private val catalog: BookCatalog,
    private val stats: ReadingStatisticsStore,
) : ViewModel() {
    data class State(
        val rows: List<ShelfBook> = emptyList(),
        val week: List<Int> = List(7) { 0 },
        val todayIndex: Int = 0,
        val total: Int = 0,
    ) {
        val today get() = week[todayIndex]
        val weekTotal get() = week.sum()
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun refresh() {
        mutableState.value = State(
            catalog.books().sortedByDescending { it.seconds }, stats.weekSecondsByDay(),
            stats.todayIndex(), stats.totalSeconds(),
        )
    }
}

internal class BackupViewModel(private val backup: ReadingBackupStore) : ViewModel() {
    enum class Phase { IDLE, PREVIEW, CONFIRM, DONE, ERROR }

    data class State(
        val busy: Boolean = false,
        val phase: Phase = Phase.IDLE,
        val message: String = "导出阅读数据，或从文件恢复",
        val details: List<String> = emptyList(),
        val error: Boolean = false,
        val canConfirm: Boolean = false,
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var prepared: ReadingRestorePreparation? = null

    fun message(text: String) {
        prepared = null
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
                    details = listOf("文件包含阅读进度、每本书时长、每日统计和累计时长"),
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
                            else "本机阅读进度和统计数据已整体替换"
                        ),
                    )
                } else {
                    State(
                        phase = Phase.ERROR,
                        message = result.message,
                        details = listOf("校验或写入失败，本机数据保持原样"),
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

    fun cancel() {
        if (busy()) return
        prepared = null
        idle()
    }

    private fun busy(): Boolean = mutableState.value.busy

    private fun idle() {
        mutableState.value = State()
    }

    private fun failure(error: Exception, fallback: String) {
        prepared = null
        val message = if (error is ReadingBackupException) {
            error.message ?: fallback
        } else {
            error.message?.let { "$fallback：$it" } ?: fallback
        }
        mutableState.value = State(phase = Phase.ERROR, message = message, error = true)
    }

    private fun previewLines(preview: ReadingBackupPreview): List<String> {
        val lines = ArrayList<String>()
        if (preview.isLegacy) {
            lines.add("旧版 v1 · 仅阅读时长 · ${formatTime(preview.exportedAt)}")
            lines.add("书 ${preview.bookCount} · ${preview.dayCount} 天 · 累计 ${com.dsh.watchreader.Prefs.duration(preview.totalSeconds)}")
            lines.add("只恢复时长，本机阅读进度不变")
            return lines
        }
        lines.add("v${preview.format} · ${formatTime(preview.exportedAt)} · ${preview.backupId?.take(8) ?: "无 ID"}")
        lines.add("书 ${preview.bookCount} · 进度 ${preview.progressCount} · ${preview.dayCount} 天 · ${com.dsh.watchreader.Prefs.duration(preview.totalSeconds)}")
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
}
