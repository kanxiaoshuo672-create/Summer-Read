package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.diagnostics.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 书内搜索的数据源。
 *
 * 阅读页直接复用 ReadingViewModel 的 BookLease，因此搜索、排版、切书和关闭
 * 共用同一把书锁；一次性打开路径（书架等）也必须通过 BookLease.use 实现。
 */
internal fun interface BookSearchSource {
    suspend fun searchBook(query: String, cancelled: BookSearch.Cancelled): List<BookSearch.Result>
}

internal class BookSearchViewModel(private val source: BookSearchSource) : ViewModel() {
    data class State(val message: String = "输入关键词，搜索当前书籍", val results: List<BookSearch.Result> = emptyList())

    private var searchJob: Job? = null
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun search(text: String, debounce: Boolean) {
        searchJob?.cancel()
        val query = text.trim { it <= ' ' }
        if (query.isEmpty()) {
            mutableState.value = State()
            return
        }
        searchJob = viewModelScope.launch {
            if (debounce) {
                mutableState.value = State("等待搜索…")
                delay(350)
            }
            mutableState.value = State("正在搜索…")
            try {
                val results = source.searchBook(query) {
                    Thread.currentThread().isInterrupted
                }
                val message = when {
                    results.isEmpty() -> "未找到匹配内容"
                    results.size >= BookSearch.LIMIT -> "已显示前 ${BookSearch.LIMIT} 条，请细化关键词"
                    else -> "找到 ${results.size} 处匹配"
                }
                mutableState.value = State(message, results)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w("BookSearch", "search failed ${AppLog.errorClass(error)}")
                mutableState.value = State("搜索失败，请重试")
            } catch (_: OutOfMemoryError) {
                AppLog.w("BookSearch", "search out of memory")
                mutableState.value = State("搜索失败，请重试")
            }
        }
    }
}
