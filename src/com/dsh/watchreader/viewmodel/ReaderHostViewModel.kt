package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.Book
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReaderSettings
import com.dsh.watchreader.repository.ReadingSessionFactory
import com.dsh.watchreader.repository.ReadingStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ReaderHostViewModel(
    private val catalog: BookCatalog,
    private val reading: ReadingStateStore,
    private val bookmarks: BookmarkStore,
    private val settings: ReaderSettings,
    private val sessions: ReadingSessionFactory,
) : ViewModel() {
    private companion object {
        const val TAG = "ReaderHost"
    }

    data class OpenRequest(val name: String, val chapter: Int, val offset: Int)

    sealed interface OpenState {
        object Idle : OpenState
        data class Loading(val request: OpenRequest) : OpenState
        data class Ready(val book: Book, val reader: ReadingViewModel, val request: OpenRequest) : OpenState
        data class Failed(val message: String) : OpenState
    }

    private val mutableOpenState = MutableStateFlow<OpenState>(OpenState.Idle)
    val openState = mutableOpenState.asStateFlow()
    private var opening: Job? = null
    private var session: ReaderModelStore? = null
    private var readerModel: ReadingViewModel? = null

    /**
     * 上一次书籍的关闭任务。切换书籍时新书籍必须等它完成再打开，
     * 避免旧 EPUB 的 ZipFile 和新资源同时读写同一个文件。
     */
    private var previousClose: Job? = null

    fun onboardingDone() = settings.onboardingDone()
    fun finishOnboarding() = settings.finishOnboarding()
    fun resumeBook(): String? = reading.resumeBook()

    fun openBook(name: String, chapter: Int, offset: Int) {
        closeBook()
        val waitFor = previousClose
        val loading = OpenState.Loading(OpenRequest(name, chapter, offset))
        mutableOpenState.value = loading
        opening = viewModelScope.launch {
            var pending: Book? = null
            try {
                // 旧书关闭完成后再初始化新书；close 运行在进程级清理调度器上，
                // 不会被本 ViewModel 的取消打断。
                waitFor?.join()
                val book = withContext(Dispatchers.IO) {
                    catalog.openBook(name).also { pending = it }
                }
                if (mutableOpenState.value !== loading) return@launch
                val owner = ReaderModelStore()
                val reader = owner.model {
                    ReadingViewModel(reading, bookmarks, settings, book, chapter, offset, sessions.create(name))
                }
                session = owner
                readerModel = reader
                pending = null
                mutableOpenState.value = OpenState.Ready(book, reader, loading.request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w(TAG, "open book failed ${AppLog.errorClass(error)}")
                if (mutableOpenState.value === loading) {
                    reading.clearResume(name)
                    mutableOpenState.value = OpenState.Failed("打开失败：${error.message}")
                }
            } finally {
                pending?.let { leaked ->
                    try {
                        leaked.close()
                    } catch (error: Exception) {
                        AppLog.w(TAG, "close pending book failed ${AppLog.errorClass(error)}")
                    }
                }
            }
        }
    }

    /**
     * 关闭当前书籍并返回实际关闭任务。
     *
     * 释放顺序固定为：取消打开任务 -> 清空 ViewModel（取消排版/计时）-> 释放 BookLease。
     * BookLease.release() 幂等，onCleared 里已经调用过也只会得到同一个 Job。
     */
    fun closeBook(): Job? {
        opening?.cancel()
        opening = null
        val model = readerModel
        readerModel = null
        session?.clear()
        session = null
        mutableOpenState.value = OpenState.Idle
        val release = model?.releaseBook()
        if (release != null) previousClose = release
        return release
    }

    override fun onCleared() {
        closeBook()
    }
}
