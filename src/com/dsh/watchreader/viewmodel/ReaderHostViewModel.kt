package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.Book
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReadingSessionFactory
import com.dsh.watchreader.repository.ReadingStateStore
import com.dsh.watchreader.repository.SettingsRepository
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
    private val settings: SettingsRepository,
    private val sessions: ReadingSessionFactory,
) : ViewModel() {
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

    fun onboardingDone() = settings.onboardingDone()
    fun finishOnboarding() = settings.finishOnboarding()
    fun resumeBook(): String? = reading.resumeBook()

    fun openBook(name: String, chapter: Int, offset: Int) {
        closeBook()
        val loading = OpenState.Loading(OpenRequest(name, chapter, offset))
        mutableOpenState.value = loading
        opening = viewModelScope.launch {
            var pending: Book? = null
            try {
                val book = withContext(Dispatchers.IO) {
                    catalog.openBook(name).also { pending = it }
                }
                if (mutableOpenState.value !== loading) return@launch
                val owner = ReaderModelStore()
                val reader = owner.model { ReadingViewModel(reading, bookmarks, settings, book, chapter, offset, sessions.create(name)) }
                session = owner
                pending = null
                mutableOpenState.value = OpenState.Ready(book, reader, loading.request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (mutableOpenState.value === loading) {
                    reading.clearResume(name)
                    mutableOpenState.value = OpenState.Failed("打开失败：${error.message}")
                }
            } finally {
                pending?.close()
            }
        }
    }

    fun closeBook() {
        opening?.cancel()
        opening = null
        session?.clear()
        session = null
        mutableOpenState.value = OpenState.Idle
    }

    override fun onCleared() = closeBook()
}
