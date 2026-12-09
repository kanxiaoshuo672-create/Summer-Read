package com.dsh.watchreader.viewmodel

import android.text.TextPaint
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.preferences.SettingsDataStore
import com.dsh.watchreader.engine.ReaderChapterLayout
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReadingStateStore
import com.dsh.watchreader.repository.SettingsRepository
import com.dsh.watchreader.reading.ReaderSessionCoordinator
import com.dsh.watchreader.reading.ReadingSessionCheckpoint
import com.dsh.watchreader.reading.ReadingSessionRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal class ReadingViewModel(
    private val reading: ReadingStateStore,
    private val bookmarks: BookmarkStore,
    private val settings: SettingsRepository,
    private val book: Book,
    initialChapter: Int,
    initialOffset: Int,
    private val session: ReaderSessionCoordinator,
) : ViewModel(), ReadingSessionCheckpoint {
    data class State(val chapter: Int, val offset: Int, val auto: Boolean = false)

    private val name = book.file().name
    private val saved = reading.progress(name)
    private val mutableState = MutableStateFlow(
        if (initialChapter >= 0) State(boundChapter(initialChapter), initialOffset.coerceAtLeast(0))
        else State(boundChapter(saved.chapter), saved.offset),
    )
    val state = mutableState.asStateFlow()
    val current get() = state.value
    val preferences get() = settings.current
    private var search: SearchHighlight? = null
    private var origin = if (initialChapter >= 0) boundChapter(saved.chapter) to saved.offset else null
    private var jumpPending = initialChapter >= 0

    fun onLayoutPositioned(offset: Int) {
        if (jumpPending) {
            jumpPending = false
            save(offset)
        } else {
            rememberOffset(offset)
        }
    }
    private val bookAccess = Mutex()
    private var layoutJob: Job? = null
    private var cachedLayout: CachedLayout? = null
    private var measuredChapter = -1
    private var measuredChars = 0

    private data class LayoutKey(
        val chapter: Int, val width: Int, val height: Int, val unit: Float,
        val color: Int, val highlight: Int, val fontSize: Float, val typeface: android.graphics.Typeface?,
        val lineSpacing: Int, val clean: Boolean, val search: SearchHighlight?,
    )

    private data class CachedLayout(val key: LayoutKey, val layout: ReaderChapterLayout)

    private var checkpointJob: Job? = null

    init {
        ReadingSessionRegistry.registerOpen()
    }

    private data class SearchHighlight(val chapter: Int, val offset: Int, val length: Int)

    fun beginReading() {
        session.open()
    }

    fun leaveReading() {
        session.end()
    }

    private fun boundChapter(chapter: Int) = chapter.coerceIn(0, maxOf(0, book.chapterCount() - 1))

    @JvmOverloads
    fun selectChapter(chapter: Int, offset: Int = 0) {
        cancelLayout()
        mutableState.value = current.copy(chapter = boundChapter(chapter), offset = offset.coerceAtLeast(0))
    }

    fun deferJump(offset: Int) {
        selectChapter(current.chapter, offset)
        jumpPending = true
    }

    fun interface LayoutCallback { fun complete(layout: ReaderChapterLayout?) }

    fun requestLayout(width: Int, height: Int, unit: Float, highlight: Int, body: TextPaint, headings: Array<TextPaint>,
                      lineSpacing: Int, clean: Boolean, callback: LayoutCallback) {
        cancelLayout()
        val index = current.chapter
        val hit = search?.takeIf { it.chapter == index }
        val key = LayoutKey(index, width, height, unit, body.color, highlight, body.textSize, body.typeface,
            lineSpacing, clean, hit)
        cachedLayout?.takeIf { it.key == key }?.let {
            publishLayout(key, it.layout, callback)
            return
        }
        cachedLayout = null
        val bodySnapshot = TextPaint(body).also { it.set(body) }
        val headingSnapshots = Array(headings.size) { i -> TextPaint(headings[i]).also { it.set(headings[i]) } }
        layoutJob = viewModelScope.launch {
            val result = try {
                bookAccess.withLock {
                    val chapter = runInterruptible(Dispatchers.IO) { ReadingEngine.readChapter(book, index, width, height) }
                    withContext(Dispatchers.Default) {
                        ReadingEngine.layout(book, chapter, index, width, height, unit, highlight,
                            bodySnapshot, headingSnapshots, lineSpacing, clean,
                            hit?.offset ?: 0, hit?.length ?: 0) { ensureActive() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            ensureActive()
            if (current.chapter == index) publishLayout(key, result, callback)
        }
    }

    private fun publishLayout(key: LayoutKey, result: ReaderChapterLayout?, callback: LayoutCallback) {
        if (result != null) {
            cachedLayout = CachedLayout(key, result)
            measuredChapter = key.chapter
            measuredChars = result.chapterChars
        }
        callback.complete(result)
    }

    fun cancelLayout() {
        layoutJob?.cancel()
        layoutJob = null
    }

    fun percent(offset: Int): Int {
        val chars = if (current.chapter == measuredChapter) measuredChars else 0
        return book.percent(current.chapter, offset, chars)
    }

    fun rememberOffset(offset: Int) {
        mutableState.value = current.copy(offset = offset)
    }

    /** 滚动中的高频保存：apply 落盘，不阻塞主线程。 */
    fun save(offset: Int) = save(offset, durable = false)

    /** 生命周期节点/切章/退出：同步 commit，确保随后离开也不丢进度。 */
    fun saveDurable(offset: Int) = save(offset, durable = true)

    private fun save(offset: Int, durable: Boolean) {
        rememberOffset(offset)
        reading.saveProgress(
            name,
            current.chapter,
            offset,
            percent(offset),
            book.chapterTitle(current.chapter).orEmpty(),
            durable,
        )
    }

    fun setAuto(active: Boolean) { mutableState.value = current.copy(auto = active) }

    fun adjustRotarySpeed(direction: Int): Boolean {
        val before = preferences.autoSpeed
        val after = (before + direction * 5).coerceIn(
            SettingsDataStore.AUTO_SPEED_MIN,
            SettingsDataStore.AUTO_SPEED_MAX,
        )
        if (after == before) return false
        settings.setAutoSpeed(after)
        return true
    }

    fun startSession() {
        if (!session.start()) return
        if (checkpointJob?.isActive == true) return
        checkpointJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(SESSION_CHECKPOINT_MS)
                session.checkpointReadingSession()
            }
        }
    }

    /** 备份/恢复前由 Registry 调用；不结束会话。 */
    override fun checkpointReadingSession(): Boolean = session.checkpointReadingSession()

    /** 退到后台：结算并暂停计时，但保留最近阅读位置。 */
    fun endSession() {
        checkpointJob?.cancel()
        checkpointJob = null
        session.pause()
    }

    fun readingSeconds(): Int = session.readingSeconds(reading.bookSeconds(name))

    fun bookmarkExists(offset: Int) = bookmarks.hasBookmark(name, current.chapter, offset)

    fun addBookmark(offset: Int, snippet: String) = bookmarks.addBookmark(name,
        Bookmark(current.chapter, offset, percent(offset), book.chapterTitle(current.chapter).orEmpty(), snippet, System.currentTimeMillis()))

    fun bookmarkCount() = bookmarks.bookmarks(name).size
    fun hasOrigin() = origin != null

    fun visitBookmark(chapter: Int, currentOffset: Int) {
        if (origin == null) origin = current.chapter to currentOffset
        selectChapter(chapter)
    }

    fun restoreOrigin(): Int {
        val (chapter, offset) = checkNotNull(origin)
        origin = null
        selectChapter(chapter)
        return offset
    }

    fun highlightSearch(chapter: Int, offset: Int, length: Int) {
        search = SearchHighlight(chapter, offset, length)
    }

    override fun onCleared() {
        cancelLayout()
        cachedLayout = null
        try {
            // A bookmark/chapter jump that never finished laying out still saves its target.
            if (jumpPending) save(current.offset)
            checkpointJob?.cancel()
            checkpointJob = null
            session.end()
        } finally {
            ReadingSessionRegistry.unregisterOpen()
            // Cleanup must outlive viewModelScope and wait for an in-flight ZIP read to leave the lock.
            CoroutineScope(Dispatchers.IO).launch { bookAccess.withLock { book.close() } }
        }
    }

    private companion object {
        const val SESSION_CHECKPOINT_MS = 30_000L
    }
}
