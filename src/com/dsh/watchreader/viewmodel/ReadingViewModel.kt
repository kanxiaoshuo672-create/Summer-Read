package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.repository.ReadingProgress
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asStateFlow
import android.text.TextPaint
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.preferences.SettingsDataStore
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.engine.ReaderChapterLayout
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReaderSettings
import com.dsh.watchreader.repository.ReadingStateStore
import com.dsh.watchreader.reading.BookLease
import com.dsh.watchreader.reading.ReaderSessionCoordinator
import com.dsh.watchreader.reading.ReadingSessionCheckpoint
import com.dsh.watchreader.reading.ReadingSessionRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal class ReadingViewModel(
    private val reading: ReadingStateStore,
    private val bookmarks: BookmarkStore,
    private val settings: ReaderSettings,
    private val book: Book,
    initialChapter: Int,
    initialOffset: Int,
    private val session: ReaderSessionCoordinator,
    /** 书签预览：不写阅读位置，也不更新最近阅读记录。 */
    private val readOnlyProgress: Boolean = false,
    /** 可注入的时间源，便于验证 Origin 的无操作过期边界。 */
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel(), ReadingSessionCheckpoint, BookSearchSource {
    data class State(val chapter: Int, val offset: Int, val auto: Boolean = false)

    private val name = book.file().name
    private val saved = reading.progress(name)
    private val savedDisplay = displayForSaved(saved)
    private val initialPosition = if (initialChapter >= 0) {
        displayForStored(initialChapter, initialOffset)
    } else {
        savedDisplay
    }
    private val mutableState = MutableStateFlow(State(initialPosition.first, initialPosition.second))
    val state = mutableState.asStateFlow()
    val current get() = state.value
    val preferences get() = settings.current
    private var search: SearchHighlight? = null
    private var origin = if (initialChapter >= 0) savedDisplay else null
    private var originAtMs = if (initialChapter >= 0) nowMs() else 0L
    private var jumpPending = initialChapter >= 0

    fun onLayoutPositioned(offset: Int) {
        if (jumpPending) {
            jumpPending = false
            save(offset)
        } else {
            rememberOffset(offset)
        }
    }
    private val lease = BookLease(book)
    private var layoutJob: Job? = null
    private var prefetchJob: Job? = null
    private var prefetchKey: LayoutKey? = null
    private var lastLayoutRequest: LayoutRequest? = null
    private data class CachedLayout(
        val layout: ReaderChapterLayout,
        val imageBytes: Long,
        val blockCount: Int,
    )

    private val cachedLayouts = LinkedHashMap<LayoutKey, CachedLayout>(4, 0.75f, true)
    private var cachedLayoutChars = 0
    private var cachedLayoutImageBytes = 0L
    private var cachedLayoutBlocks = 0
    private var measuredChapter = -1
    private var measuredChars = 0

    private data class LayoutKey(
        val chapter: Int, val width: Int, val height: Int, val unit: Float,
        val color: Int, val highlight: Int, val fontSize: Float, val typeface: android.graphics.Typeface?,
        val lineSpacing: Int, val clean: Boolean, val search: SearchHighlight?, val txtChapterLimit: Int,
    )

    private data class LayoutRequest(
        val width: Int,
        val height: Int,
        val unit: Float,
        val highlight: Int,
        val body: TextPaint,
        val headings: Array<TextPaint>,
        val lineSpacing: Int,
        val clean: Boolean,
        val txtChapterLimit: Int,
    ) {
        fun key(chapter: Int, search: SearchHighlight?): LayoutKey =
            LayoutKey(
                chapter, width, height, unit, body.color, highlight, body.textSize, body.typeface,
                lineSpacing, clean, search?.takeIf { it.chapter == chapter }, txtChapterLimit,
            )
    }

    private var checkpointJob: Job? = null

    /**
     * ViewModel 清理后仍可能有 ReaderView 的延迟回调/滚动消息；它们不能再写旧书
     * 的进度，否则用户切到新书后会被旧位置覆盖。
     */
    @Volatile
    private var acceptingSaves = true

    /** 表冠调速的未落盘草稿；null 表示没有待写值。 */
    private var draftAutoSpeed: Int? = null

    init {
        ReadingSessionRegistry.registerOpen()
    }

    private data class SearchHighlight(val chapter: Int, val offset: Int, val length: Int)

    /** 阅读页内搜索：复用唯一 [BookLease]，不会在切书/关闭时绕过所有权。 */
    override suspend fun searchBook(query: String, cancelled: BookSearch.Cancelled): List<BookSearch.Result> {
        cancelPrefetch()
        return lease.withBook { book ->
            // 锁内切到 IO 并保持可中断：搜索被取消时不会继续霸占租约锁。
            withContext(Dispatchers.IO) {
                runInterruptible { BookSearch.search(book, query, cancelled) }
            }
        }
    }

    /** 阅读菜单字数：同样在阅读所有权锁内读取，避免与排版/关闭并发。 */
    suspend fun countWords(): Long {
        cancelPrefetch()
        return lease.withBook { book ->
            withContext(Dispatchers.IO) { runInterruptible { book.charCount() } }
        }
    }

    fun bookName(): String = name

    fun beginReading() {
        // 旧版本没有每段进度，先把开卷位置作为基线，避免第一次结算把已读部分算进今天。
        session.notePercent(saved.percent)
        // 预览不登记最近阅读会话；计时仍可正常进行，退出时也不会覆盖最近书籍。
        if (!readOnlyProgress) session.open()
    }

    fun leaveReading() {
        session.end()
    }

    private fun boundChapter(chapter: Int) = chapter.coerceIn(0, maxOf(0, book.chapterCount() - 1))

    private fun boundCanonicalChapter(chapter: Int) =
        chapter.coerceIn(0, maxOf(0, book.canonicalChapterCount() - 1))

    private fun displayForStored(chapter: Int, offset: Int): Pair<Int, Int> =
        book.toDisplayPosition(boundCanonicalChapter(chapter), offset.coerceAtLeast(0))

    private fun displayForSaved(progress: ReadingProgress): Pair<Int, Int> =
        displayForStored(restoredCanonicalChapter(progress), progress.offset)

    /**
     * 旧进度恢复：章节识别规则变化后，持久化的 chapter 下标可能整体偏移。
     * 先看同下标标题是否仍一致；不一致时在附近 ±4 章找相同标题，找到就改用它。
     * 找不到则保留原下标，至少不会因为一次升级把读者扔到另一本书的开头。
     *
     * 这里比较的是规范/物理章节标题；TXT 长章分段只影响展示，不会改动持久化下标。
     */
    private fun restoredCanonicalChapter(progress: ReadingProgress): Int {
        val base = boundCanonicalChapter(progress.chapter)
        val title = progress.title
        if (title.isBlank()) return base
        if (book.canonicalChapterTitle(base) == title) return base
        for (delta in 1..4) {
            val before = base - delta
            if (before >= 0 && book.canonicalChapterTitle(before) == title) return before
            val after = base + delta
            if (after < book.canonicalChapterCount() && book.canonicalChapterTitle(after) == title) return after
        }
        return base
    }

    @JvmOverloads
    fun selectChapter(chapter: Int, offset: Int = 0) {
        // 章节切换/书签/跳转都可能是跳跃：只更新进度基线，不把中间内容算作已读。
        session.markJump()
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
        val bodySnapshot = TextPaint(body).also { it.set(body) }
        val headingSnapshots = Array(headings.size) { i -> TextPaint(headings[i]).also { it.set(headings[i]) } }
        val request = LayoutRequest(
            width, height, unit, highlight, bodySnapshot, headingSnapshots,
            lineSpacing, clean, preferences.txtChapterLimit,
        )
        lastLayoutRequest = request
        val key = request.key(index, search)
        val prefetch = prefetchKey
        if (prefetch != null && prefetch != key) cancelPrefetch()
        cachedLayouts[key]?.let {
            publishLayout(key, it.layout, callback)
            return
        }
        layoutJob = viewModelScope.launch {
            val result = try {
                // Reading and closing share the lease lock: close waits for an in-flight
                // ZIP/XHTML read, and a read cannot start once release() has been called.
                lease.withBook { ownedBook ->
                    cachedLayouts[key]?.let { return@withBook it.layout }
                    val chapter = runInterruptible(Dispatchers.IO) {
                        ReadingEngine.readChapter(ownedBook, index, request.width, request.height)
                    }
                    withContext(Dispatchers.Default) {
                        ReadingEngine.layout(ownedBook, chapter, index, request.width, request.height,
                            request.unit, request.highlight,
                            request.body, request.headings, request.lineSpacing, request.clean,
                            hit?.offset ?: 0, hit?.length ?: 0) { ensureActive() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w(TAG, "layout failed chapter=$index ${AppLog.errorClass(error)}")
                null
            } catch (_: OutOfMemoryError) {
                AppLog.w(TAG, "layout out of memory chapter=$index; clearing layout cache")
                clearLayoutCache()
                null
            }
            ensureActive()
            if (current.chapter == index) publishLayout(key, result, callback)
        }
    }

    /** 只在用户接近章末时由 ReaderView 触发；结果进入有界缓存，不改变当前进度。 */
    fun prefetchChapter(chapter: Int) {
        if (chapter !in 0 until book.chapterCount() || chapter == current.chapter) return
        val request = lastLayoutRequest ?: return
        val searchHit = search
        val key = request.key(chapter, searchHit)
        if (cachedLayouts.containsKey(key)) return
        if (prefetchKey == key && prefetchJob?.isActive == true) return
        cancelPrefetch()
        prefetchKey = key
        prefetchJob = viewModelScope.launch {
            try {
                lease.withBook { ownedBook ->
                    if (cachedLayouts.containsKey(key)) return@withBook
                    val chapterData = runInterruptible(Dispatchers.IO) {
                        ReadingEngine.readChapter(ownedBook, chapter, request.width, request.height, loadImages = false)
                    }
                    if (chapterData.chars > MAX_CACHED_LAYOUT_CHARS ||
                        chapterData.blocks.size > MAX_CACHED_LAYOUT_BLOCKS ||
                        chapterData.blocks.any { it.type == Block.IMAGE }
                    ) return@withBook
                    val hit = searchHit?.takeIf { it.chapter == chapter }
                    val layout = withContext(Dispatchers.Default) {
                        ReadingEngine.layout(
                            ownedBook, chapterData, chapter, request.width, request.height,
                            request.unit, request.highlight, request.body, request.headings,
                            request.lineSpacing, request.clean,
                            hit?.offset ?: 0, hit?.length ?: 0,
                        ) { ensureActive() }
                    }
                    rememberPrefetchedLayout(key, layout)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w(TAG, "prefetch layout failed chapter=$chapter ${AppLog.errorClass(error)}")
            } catch (_: OutOfMemoryError) {
                AppLog.w(TAG, "prefetch layout out of memory chapter=$chapter; clearing layout cache")
                clearLayoutCache()
            } finally {
                if (prefetchKey == key) {
                    prefetchKey = null
                    prefetchJob = null
                }
            }
        }
    }

    private fun cancelPrefetch() {
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchKey = null
    }

    private fun publishLayout(key: LayoutKey, result: ReaderChapterLayout?, callback: LayoutCallback) {
        if (result != null) {
            // 字体/排版变化会重新计算百分比，这不是阅读进度增长。
            if (measuredChapter == key.chapter && measuredChars != result.chapterChars) session.markJump()
            rememberLayout(key, result)
            measuredChapter = key.chapter
            measuredChars = result.chapterChars
        }
        callback.complete(result)
    }

    private fun rememberLayout(key: LayoutKey, layout: ReaderChapterLayout) {
        val chars = layout.chapterChars.coerceAtLeast(0)
        val images = imageBytes(layout)
        val blocks = layout.blocks.size
        cachedLayouts.remove(key)?.let {
            cachedLayoutChars -= it.layout.chapterChars
            cachedLayoutImageBytes -= it.imageBytes
            cachedLayoutBlocks -= it.blockCount
        }
        if (images > MAX_CACHED_LAYOUT_IMAGE_BYTES || blocks > MAX_CACHED_LAYOUT_BLOCKS) return
        if (chars > MAX_CACHED_LAYOUT_CHARS) {
            clearLayoutCache()
            cachedLayouts[key] = CachedLayout(layout, images, blocks)
            cachedLayoutChars = chars
            cachedLayoutImageBytes = images
            cachedLayoutBlocks = blocks
            return
        }
        cachedLayouts[key] = CachedLayout(layout, images, blocks)
        cachedLayoutChars += chars
        cachedLayoutImageBytes += images
        cachedLayoutBlocks += blocks
        val iterator = cachedLayouts.entries.iterator()
        while ((cachedLayouts.size > MAX_CACHED_LAYOUTS ||
                cachedLayoutChars > MAX_CACHED_LAYOUT_CHARS ||
                cachedLayoutImageBytes > MAX_CACHED_LAYOUT_IMAGE_BYTES ||
                cachedLayoutBlocks > MAX_CACHED_LAYOUT_BLOCKS) &&
            iterator.hasNext()
        ) {
            val entry = iterator.next()
            iterator.remove()
            cachedLayoutChars -= entry.value.layout.chapterChars
            cachedLayoutImageBytes -= entry.value.imageBytes
            cachedLayoutBlocks -= entry.value.blockCount
        }
    }

    private fun rememberPrefetchedLayout(key: LayoutKey, layout: ReaderChapterLayout) {
        if (cachedLayouts.containsKey(key)) return
        if (cachedLayouts.size >= MAX_CACHED_LAYOUTS) return
        val chars = layout.chapterChars.coerceAtLeast(0)
        val images = imageBytes(layout)
        val blocks = layout.blocks.size
        if (chars > MAX_CACHED_LAYOUT_CHARS ||
            cachedLayoutChars + chars > MAX_CACHED_LAYOUT_CHARS ||
            images > MAX_CACHED_LAYOUT_IMAGE_BYTES ||
            cachedLayoutImageBytes + images > MAX_CACHED_LAYOUT_IMAGE_BYTES ||
            blocks > MAX_CACHED_LAYOUT_BLOCKS ||
            cachedLayoutBlocks + blocks > MAX_CACHED_LAYOUT_BLOCKS
        ) return
        cachedLayouts[key] = CachedLayout(layout, images, blocks)
        cachedLayoutChars += chars
        cachedLayoutImageBytes += images
        cachedLayoutBlocks += blocks
    }

    private fun imageBytes(layout: ReaderChapterLayout): Long {
        var total = 0L
        for (block in layout.blocks) {
            val bitmap = block.bitmap ?: continue
            total += bitmap.allocationByteCount.toLong()
        }
        return total
    }

    private fun clearLayoutCache() {
        cachedLayouts.clear()
        cachedLayoutChars = 0
        cachedLayoutImageBytes = 0L
        cachedLayoutBlocks = 0
    }

    fun cancelLayout() {
        layoutJob?.cancel()
        layoutJob = null
    }

    fun percent(offset: Int): Int = percent(offset, atEnd = false)

    /**
     * @param atEnd 阅读页已经显示到本书末章末尾。末页顶行的字符位置通常还差
     *   1%–3%，按顶行算永远是 99%，所以整本读完时直接记 100%。
     */
    fun percent(offset: Int, atEnd: Boolean): Int {
        if (atEnd) return 100
        val chars = if (current.chapter == measuredChapter) measuredChars else 0
        return book.percent(current.chapter, offset, chars)
    }

    fun rememberOffset(offset: Int) {
        mutableState.value = current.copy(offset = offset)
    }

    /** 滚动中的高频保存：apply 落盘，不阻塞主线程。 */
    fun save(offset: Int) = save(offset, atEnd = false)

    fun save(offset: Int, atEnd: Boolean) = save(offset, atEnd, durable = false)

    /** 生命周期节点/切章/退出：同步 commit，确保随后离开也不丢进度。 */
    fun saveDurable(offset: Int) = saveDurable(offset, atEnd = false)

    fun saveDurable(offset: Int, atEnd: Boolean) = save(offset, atEnd, durable = true)

    private fun save(offset: Int, atEnd: Boolean, durable: Boolean) {
        if (!acceptingSaves) return
        rememberOffset(offset)
        val pct = percent(offset, atEnd)
        session.notePercent(pct)
        // 预览只保留内存中的位置与阅读统计，不落盘章节/偏移/百分比/最近阅读。
        if (readOnlyProgress) return
        val canonical = book.toCanonicalPosition(current.chapter, offset)
        reading.saveProgress(
            name,
            canonical.first,
            canonical.second,
            pct,
            book.canonicalChapterTitle(canonical.first).orEmpty(),
            durable,
        )
    }

    fun setAuto(active: Boolean) { mutableState.value = current.copy(auto = active) }

    /**
     * 自动滚屏速度：表冠拖动期间的草稿值优先。
     *
     * 表冠每格都会触发一次调速，直接写回设置等于每次都重写整份 reader prefs；
     * 草稿只留在内存里，由 [flushAutoSpeed] 在停自动滚屏/退出阅读时落盘一次。
     */
    fun autoSpeed(): Int = draftAutoSpeed ?: preferences.autoSpeed

    fun adjustRotarySpeed(direction: Int): Boolean {
        val before = autoSpeed()
        val after = (before + direction * 5).coerceIn(
            SettingsDataStore.AUTO_SPEED_MIN,
            SettingsDataStore.AUTO_SPEED_MAX,
        )
        if (after == before) return false
        draftAutoSpeed = after
        return true
    }

    /** 把表冠调速写回设置；没有草稿或数值未变时不产生任何磁盘写入。 */
    fun flushAutoSpeed() {
        val value = draftAutoSpeed ?: return
        draftAutoSpeed = null
        if (value != preferences.autoSpeed) settings.setAutoSpeed(value)
    }

    fun startSession() {
        if (!acceptingSaves) return
        // 不在这里覆盖 beginReading 记下的开卷百分比：首次排版前 chapterChars 还是 0，
        // 按章首算会低估，反而把本章已读部分算成新进度。
        if (!session.start()) {
            AppLog.w(TAG, "session start failed")
            return
        }
        if (checkpointJob?.isActive == true) return
        checkpointJob = viewModelScope.launch(Dispatchers.IO) {
            var failureLogged = false
            while (isActive) {
                delay(SESSION_CHECKPOINT_MS)
                val settled = session.checkpointReadingSession()
                if (!settled && !failureLogged) {
                    AppLog.w(TAG, "checkpoint failed; will retry on next tick")
                    failureLogged = true
                } else if (settled) {
                    failureLogged = false
                }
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

    fun bookmarkExists(offset: Int): Boolean {
        val canonical = book.toCanonicalPosition(current.chapter, offset)
        return bookmarks.hasBookmark(name, canonical.first, canonical.second)
    }

    fun addBookmark(offset: Int, snippet: String): Boolean {
        val canonical = book.toCanonicalPosition(current.chapter, offset)
        return bookmarks.addBookmark(name,
            Bookmark(
                canonical.first,
                canonical.second,
                percent(offset),
                book.chapterTitle(current.chapter).orEmpty(),
                snippet,
                System.currentTimeMillis(),
            ))
    }

    fun bookmarkCount() = bookmarks.bookmarks(name).size
    fun hasOrigin(): Boolean {
        pruneExpiredOrigin()
        return origin != null
    }

    /** 返回原位剩余有效时间；没有 origin 或已过期时返回 0。 */
    fun originRemainingMs(): Long {
        pruneExpiredOrigin()
        if (origin == null) return 0L
        return (ORIGIN_TTL_MS - (nowMs() - originAtMs)).coerceAtLeast(0L)
    }

    private fun pruneExpiredOrigin() {
        if (origin == null) return
        if (nowMs() - originAtMs >= ORIGIN_TTL_MS) {
            origin = null
            originAtMs = 0L
        }
    }

    private fun rememberOrigin() {
        pruneExpiredOrigin()
        if (origin == null) {
            origin = current.chapter to current.offset
            originAtMs = nowMs()
        }
    }

    /**
     * 书签保存的是规范章节坐标；这里换算成当前阈值下的展示章节并返回段内偏移。
     */
    fun visitBookmark(chapter: Int, offset: Int): Int {
        rememberOrigin()
        val target = displayForStored(chapter, offset)
        selectChapter(target.first)
        return target.second
    }

    /** 搜索结果本身已经是当前展示章节坐标，不能再做规范坐标换算。 */
    fun visitSearchResult(chapter: Int) {
        rememberOrigin()
        selectChapter(chapter)
    }

    /**
     * 设置里改写了 TXT 分段阈值：保持同一处正文，换算到新阈值下的展示章节。
     * 书签返回位置和搜索高亮都按旧阈值产生，前者一并换算，后者直接丢弃。
     */
    fun remapForLimit(offset: Int, oldLimit: Int, newLimit: Int): Int {
        val stored = book.toCanonicalPosition(current.chapter, offset, oldLimit)
        val target = book.toDisplayPosition(stored.first, stored.second, newLimit)
        pruneExpiredOrigin()
        origin?.let { (chapter, currentOffset) ->
            val canonical = book.toCanonicalPosition(chapter, currentOffset, oldLimit)
            origin = book.toDisplayPosition(canonical.first, canonical.second, newLimit)
        }
        search = null
        selectChapter(target.first, target.second)
        return target.second
    }

    /** 目录快滑确认：先保护初始 origin，再选择目标章节。 */
    fun visitChapter(chapter: Int) {
        rememberOrigin()
        selectChapter(chapter)
    }

    fun restoreOrigin(): Int {
        pruneExpiredOrigin()
        val entry = origin ?: return current.offset
        origin = null
        originAtMs = 0L
        selectChapter(entry.first)
        return entry.second
    }

    fun highlightSearch(chapter: Int, offset: Int, length: Int) {
        search = SearchHighlight(chapter, offset, length)
    }

    /**
     * 把书籍关闭任务从 ViewModel 生命周期中拿出来：viewModelScope 在这里已经/即将
     * 被取消，close 必须继续执行并等待正在读取的 ZIP 退出锁。幂等由 BookLease 保证。
     */
    internal fun releaseBook(): Job {
        cancelLayout()
        cancelPrefetch()
        return lease.release()
    }

    override fun onCleared() {
        cancelLayout()
        cancelPrefetch()
        lastLayoutRequest = null
        clearLayoutCache()
        try {
            // A bookmark/chapter jump that never finished laying out still saves its target.
            // Durable save runs before the lease is released, so a subsequent close cannot
            // drop the final reading position.
            if (jumpPending) saveDurable(current.offset)
            flushAutoSpeed()
            checkpointJob?.cancel()
            checkpointJob = null
            session.end()
        } catch (error: Exception) {
            if (error !is CancellationException) {
                AppLog.w(TAG, "cleanup before book close failed ${AppLog.errorClass(error)}")
            }
        } finally {
            // 清理时最后一次 saveDurable 已经完成；之后到达的滚动/跳章回调只允许
            // 被丢弃，不能再写旧书进度。
            acceptingSaves = false
            ReadingSessionRegistry.unregisterOpen()
            releaseBook()
        }
    }

    private companion object {
        const val TAG = "Reading"
        const val MAX_CACHED_LAYOUTS = 3
        const val MAX_CACHED_LAYOUT_CHARS = 24_000
        const val MAX_CACHED_LAYOUT_IMAGE_BYTES = 4L * 1024L * 1024L
        const val MAX_CACHED_LAYOUT_BLOCKS = 4_000
        // 会话中途只需防丢，30 秒一次 commit 对表盘闪存和电量都太密；退出时仍会同步结算。
        const val SESSION_CHECKPOINT_MS = 60_000L
        /** 返回原位只保留两分钟；期间没有返回就让它自然失效。 */
        const val ORIGIN_TTL_MS = 2 * 60 * 1000L
    }
}
