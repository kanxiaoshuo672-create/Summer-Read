package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.Limits
import kotlinx.coroutines.flow.asStateFlow
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.repository.BookImportStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ImportViewModel(private val repository: BookImportStore) : ViewModel() {
    data class State(
        val busy: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val current: String = "",
        val message: String = "多选 TXT / EPUB 后自动导入",
        val duplicateId: Long? = null,
        val result: Int? = null,
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var batch: BookImportStore.ImportBatch? = null
    private var duplicate: CompletableDeferred<Boolean>? = null
    private var nextDuplicateId = 0L

    fun start(tree: Uri?, uris: List<Uri>) {
        cancel()
        val active = repository.newImport()
        batch = active
        mutableState.value = State(busy = true, message = "正在扫描文件…")
        job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    active.run(tree, uris, progress = { done, total, name ->
                        withContext(Dispatchers.Main.immediate) {
                            if (batch === active) mutableState.value = State(true, done, total, name, "正在导入…")
                        }
                    }, keepBoth = { name ->
                        withContext(Dispatchers.Main.immediate) { batch === active && askKeepBoth(name) }
                    })
                }
                if (batch !== active) return@launch
                batch = null
                val skipped = result.total - result.saved
                val suffix = if (skipped > 0) " · 跳过 $skipped 个" else ""
                val message = when {
                    result.total == 0 -> "没有找到 .txt / .epub 文件"
                    result.oversize > 0 -> "已导入 ${result.saved} 本 · 跳过 ${result.oversize} 个超出格式大小上限的文件（TXT ${Limits.sizeLabel(Limits.TXT_BYTES)}，SAF ${Limits.sizeLabel(Limits.SAF_BYTES)}）"
                    else -> "已导入 ${result.saved} 本$suffix"
                }
                mutableState.value = State(message = message, result = result.saved.takeIf { result.total > 0 })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (batch === active) {
                    batch = null
                    message("读取文件失败")
                }
            }
        }
    }

    private suspend fun askKeepBoth(name: String): Boolean {
        val choice = CompletableDeferred<Boolean>()
        duplicate = choice
        mutableState.value = state.value.copy(current = name, duplicateId = ++nextDuplicateId)
        return choice.await()
    }

    fun choose(id: Long, keep: Boolean) {
        if (state.value.duplicateId != id) return
        val choice = duplicate
        duplicate = null
        mutableState.value = state.value.copy(duplicateId = null)
        choice?.complete(keep)
    }

    fun cancel() {
        val active = batch ?: return
        batch = null
        val saved = active.cancel()
        job?.cancel()
        duplicate?.cancel()
        duplicate = null
        message("已取消 · 已导入 $saved 本")
    }

    fun message(text: String) { mutableState.value = State(message = text) }

    fun reset() {
        cancel()
        mutableState.value = State()
    }

    override fun onCleared() = cancel()
}
