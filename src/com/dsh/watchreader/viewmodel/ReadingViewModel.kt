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
import com.dsh.watchreader.Prefs
import com.dsh.watchreader.engine.ReaderChapterLayout
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReadingStateStore
import com.dsh.watchreader.repository.SettingsRepository
import com.dsh.watchreader.reading.ReadingSessionCheckpoint
import com.dsh.watchreader.reading.ReadingSessionChunk
import com.dsh.watchreader.reading.ReadingSessionClock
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

    private val session = ReadingSessionClock()
    private val sessionLock = Any()

    init {
        ReadingSessionRegistry.registerOpen()
    }
    private val pendingChunks = ArrayDeque<ReadingSessionChunk>()
    private var checkpointJob: Job? = null
    private var sessionRegistered = false

    private data class SearchHighlight(val chapter: Int, val offset: Int, val length: Int)

    fun beginReading() = reading.startReading(name)

    fun leaveReading() {
        endSession()
        reading.stopReading()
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

    fun save(offset: Int) {
        rememberOffset(offset)
        reading.saveProgress(name, current.chapter, offset, percent(offset), book.chapterTitle(current.chapter).orEmpty())
    }

    fun setAuto(active: Boolean) { mutableState.value = current.copy(auto = active) }

    fun adjustRotarySpeed(direction: Int): Boolean {
        val before = preferences.autoSpeed
        val after = (before + direction * 5).coerceIn(Prefs.AUTO_SPEED_MIN, Prefs.AUTO_SPEED_MAX)
        if (after == before) return false
        settings.setAutoSpeed(after)
        return true
    }

    fun startSession() {
        synchronized(sessionLock) {
            if (session.isRunning()) return
            // 上一次 end/checkpoint 写盘失败时先重试，避免这几十秒永久丢失。
            if (pendingChunks.isNotEmpty()) commitLocked(null)
            if (!session.start()) return
            sessionRegistered = true
            ReadingSessionRegistry.register(this)
            startCheckpointLoopLocked()
        }
    }

    /** 备份/恢复前由 ReadingSessionRegistry 调用：提交当前整秒但不结束会话。 */
    override fun checkpointReadingSession(): Boolean = synchronized(sessionLock) {
        commitLocked(session.checkpoint())
    }

    private fun commitLocked(chunk: ReadingSessionChunk?): Boolean {
        if (chunk != null && chunk.seconds > 0) pendingChunks.addLast(chunk)
        while (pendingChunks.isNotEmpty()) {
            val next = pendingChunks.first()
            val ok = try {
                reading.recordReading(name, next.seconds, next.startWallMs)
            } catch (_: Exception) {
                false
            }
            if (!ok) return false
            pendingChunks.removeFirst()
        }
        return true
    }

    private fun startCheckpointLoopLocked() {
        if (checkpointJob?.isActive == true) return
        checkpointJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(SESSION_CHECKPOINT_MS)
                checkpointReadingSession()
            }
        }
    }

    fun readingSeconds(): Int =
        reading.bookSeconds(name) + pendingChunks.sumOf { it.seconds } + session.currentSeconds()

    fun endSession() {
        synchronized(sessionLock) {
            val chunk = session.stop()
            checkpointJob?.cancel()
            checkpointJob = null
            if (sessionRegistered) {
                sessionRegistered = false
                ReadingSessionRegistry.unregister(this)
            }
            commitLocked(chunk)
        }
    }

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
            endSession()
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
