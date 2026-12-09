package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.Book
import com.dsh.watchreader.repository.BookCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 阅读菜单里的全书字数：先读缓存，没统计过就用当前已打开的书籍补一次。 */
internal class BookWordCountViewModel(
    private val catalog: BookCatalog,
    private val book: Book,
) : ViewModel() {
    private val mutableState = MutableStateFlow<Long?>(null)
    val wordCount = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            val name = book.file().name
            val cached = withContext(Dispatchers.IO) { catalog.cachedWordCount(name) }
            if (cached != null) {
                mutableState.value = cached
                return@launch
            }
            val count = try {
                withTimeoutOrNull(TIMEOUT_MS) {
                    runInterruptible(Dispatchers.IO) { book.charCount() }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (count != null) {
                mutableState.value = count
                withContext(Dispatchers.IO) { catalog.cacheWordCount(name, count) }
            }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
