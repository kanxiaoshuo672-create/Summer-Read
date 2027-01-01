package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.flow.asStateFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.repository.BookCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 阅读菜单里的全书字数：先读缓存，没统计过就在阅读页的 BookLease 内补一次。
 *
 * 不能直接持有打开中的 [book] 调 charCount()：那会绕过租约锁，与排版/切书并发
 * 时可能碰到已关闭的 ZIP 句柄。所有读取都经 ReadingViewModel 转发。
 */
internal class BookWordCountViewModel(
    private val catalog: BookCatalog,
    private val reader: ReadingViewModel,
) : ViewModel() {
    private val name = reader.bookName()
    private val mutableState = MutableStateFlow<Long?>(null)
    val wordCount = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { catalog.cachedWordCount(name) }
            if (cached != null) {
                mutableState.value = cached
                return@launch
            }
            val count = try {
                withTimeoutOrNull(TIMEOUT_MS) { reader.countWords() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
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
