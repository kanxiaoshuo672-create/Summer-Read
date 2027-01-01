package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.viewmodel.model
import kotlinx.coroutines.flow.asStateFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.watchreader.Book
import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReaderSettings
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingSessionFactory
import com.dsh.watchreader.repository.ReadingStateStore
import com.dsh.watchreader.repository.ShelfPreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 合集里下一本未读分卷；与当前书籍的打开状态解耦，晚到只更新这个值。 */
internal data class NextBook(val name: String, val title: String?)

/**
 * 下一卷的完整快照：[resolved] 表示后台查询已经结束；查询完成但确实没有下一卷时，
 * [book] 为 null 且 [resolved] 为 true。两者必须在同一个 StateFlow 中发布，阅读页
 * 才能原子地区分“还在查”和“查完了但没有”。
 */
internal data class NextBookState(val book: NextBook?, val resolved: Boolean)

internal class ReaderHostViewModel(
    private val catalog: BookCatalog,
    private val shelf: ShelfPreferencesStore,
    private val collections: ReadingCollectionSource,
    private val reading: ReadingStateStore,
    private val bookmarks: BookmarkStore,
    private val settings: ReaderSettings,
    private val sessions: ReadingSessionFactory,
) : ViewModel() {
    private companion object {
        const val TAG = "ReaderHost"
    }

    data class OpenRequest(
        val name: String,
        val chapter: Int,
        val offset: Int,
        val auto: Boolean = false,
        val preview: Boolean = false,
    )

    sealed interface OpenState {
        object Idle : OpenState
        data class Loading(val request: OpenRequest) : OpenState
        data class Ready(
            val book: Book,
            val reader: ReadingViewModel,
            val request: OpenRequest,
        ) : OpenState
        data class Failed(val message: String) : OpenState
    }

    private val mutableOpenState = MutableStateFlow<OpenState>(OpenState.Idle)
    val openState = mutableOpenState.asStateFlow()

    /**
     * 下一卷是独立状态：它可能在当前书 Ready 之后才查完，甚至查询失败。
     * 阅读页只更新“下一本”按钮，不会因此重建阅读器或重新初始化 ViewModel。
     */
    private val mutableNextState = MutableStateFlow(NextBookState(book = null, resolved = false))
    val nextState = mutableNextState.asStateFlow()

    private var opening: Job? = null
    private var nextLookup: Job? = null
    private var session: ReaderModelStore? = null
    private var readerModel: ReadingViewModel? = null

    /** 每次 open/close 递增；旧打开任务和旧下一卷查询都不能污染当前状态。 */
    private var generation = 0L

    /**
     * 上一次书籍的关闭任务。切换书籍时新书籍必须等它完成再打开，
     * 避免旧 EPUB 的 ZipFile 和新资源同时读写同一个文件。
     */
    private var previousClose: Job? = null

    fun onboardingDone() = settings.onboardingDone()
    fun finishOnboarding() = settings.finishOnboarding()
    fun resumeBook(): String? = reading.resumeBook()

    fun openBook(name: String, chapter: Int, offset: Int, auto: Boolean = false, preview: Boolean = false) {
        closeBook()
        mutableNextState.value = NextBookState(book = null, resolved = false)
        val waitFor = previousClose
        val request = OpenRequest(name, chapter, offset, auto, preview)
        val loading = OpenState.Loading(request)
        val requestGeneration = generation
        mutableOpenState.value = loading
        opening = viewModelScope.launch {
            var pending: Book? = null
            try {
                // 旧书关闭完成后再初始化新书；close 运行在进程级清理调度器上，
                // 不会被本 ViewModel 的取消打断。
                waitFor?.join()
                pending = withContext(Dispatchers.IO) { catalog.openBook(name) }
                if (!isCurrent(requestGeneration, loading)) return@launch
                val book = pending ?: return@launch
                val owner = ReaderModelStore()
                val reader = owner.model {
                    ReadingViewModel(
                        reading, bookmarks, settings, book, chapter, offset, sessions.create(name),
                        readOnlyProgress = preview,
                    )
                }
                session = owner
                readerModel = reader
                pending = null
                // 当前书一就绪就发布；下一卷查询在下面单独启动，不占用 Ready 时延。
                mutableOpenState.value = OpenState.Ready(book = book, reader = reader, request = request)
                lookupNext(requestGeneration, name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w(TAG, "open book failed ${AppLog.errorClass(error)}")
                if (mutableOpenState.value === loading) {
                    reading.clearResume(name)
                    mutableOpenState.value = OpenState.Failed("打开失败：${error.message}")
                }
            } catch (_: OutOfMemoryError) {
                AppLog.w(TAG, "open book out of memory")
                if (mutableOpenState.value === loading) {
                    reading.clearResume(name)
                    mutableOpenState.value = OpenState.Failed("打开失败：内存不足")
                }
            } finally {
                pending?.let { leaked ->
                    try {
                        leaked.close()
                    } catch (error: Exception) {
                        AppLog.w(TAG, "close pending book failed ${AppLog.errorClass(error)}")
                    } catch (_: OutOfMemoryError) {
                        AppLog.w(TAG, "close pending book out of memory")
                    }
                }
            }
        }
    }

    private fun isCurrent(requestGeneration: Long, loading: OpenState.Loading): Boolean =
        requestGeneration == generation && mutableOpenState.value === loading

    /**
     * 在后台单独查下一卷，只更新 [nextState]。
     *
     * 查询失败、取消或结果晚到都不会改变当前 [OpenState]；写入前同时校验
     * generation 和当前 Ready 的书名，快速连续切书时旧结果会被直接丢弃。
     */
    private fun lookupNext(requestGeneration: Long, name: String) {
        nextLookup?.cancel()
        nextLookup = viewModelScope.launch(Dispatchers.IO) {
            val next = try {
                nextInCollection(name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w(TAG, "next book lookup failed ${AppLog.errorClass(error)}")
                null
            } catch (_: OutOfMemoryError) {
                AppLog.w(TAG, "next book lookup out of memory")
                null
            }
            if (!isActive) return@launch
            withContext(Dispatchers.Main.immediate) {
                if (requestGeneration != generation) return@withContext
                val ready = mutableOpenState.value as? OpenState.Ready ?: return@withContext
                if (ready.request.name != name) return@withContext
                val book = next?.let { NextBook(it, SeriesTitle.baseTitle(it)) }
                // 书名和 resolved 一次发布，阅读页不会看到半更新的状态。
                mutableNextState.value = NextBookState(book = book, resolved = true)
            }
        }
    }

    /** 一次合集快照同时取合集与自动合并豁免，避免打开书时重复读同一份 JSON。 */
    private fun nextInCollection(name: String): String? {
        val books = orderShelfBooks(catalog.books(), shelf.shelfOrder)
        if (books.isEmpty()) return null
        val snapshot = collections.snapshot()
        return CollectionOrder.nextUnread(
            current = name,
            books = books,
            collections = snapshot.collections,
            autoIgnored = snapshot.autoIgnored,
        )
    }

    /**
     * 关闭当前书籍并返回实际关闭任务。
     *
     * 释放顺序固定为：取消打开任务 -> 清空 ViewModel（取消排版/计时）-> 释放 BookLease。
     * BookLease.release() 幂等，onCleared 里已经调用过也只会得到同一个 Job。
     */
    fun closeBook(): Job? {
        // 先让所有旧任务失效，再取消打开/下一卷查询；旧任务即使已经从 IO 返回，
        // 也会在发布状态前被 generation 检查拦下。
        generation++
        opening?.cancel()
        opening = null
        nextLookup?.cancel()
        nextLookup = null
        mutableNextState.value = NextBookState(book = null, resolved = false)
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
