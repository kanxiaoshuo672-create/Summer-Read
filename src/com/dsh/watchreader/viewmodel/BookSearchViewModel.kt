package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.BookSearch
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.BookSearchStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal class BookSearchViewModel(private val repository: BookSearchStore, private val name: String) : ViewModel() {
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
                val results = runInterruptible(Dispatchers.IO) { repository.searchBook(name, query) }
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
            }
        }
    }

}
