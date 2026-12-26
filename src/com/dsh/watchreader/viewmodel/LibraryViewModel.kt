package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.flow.asStateFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ShelfPreferencesStore
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingStatisticsSource
import com.dsh.watchreader.repository.ShelfBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

internal val ShelfBook.title: String
    get() = name.lastIndexOf('.').let { if (it > 0) name.substring(0, it) else name }

private fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000L

internal fun List<ShelfBook>.matching(query: String): List<ShelfBook> {
    val normalized = query.trim { it <= ' ' }.lowercase(Locale.ROOT)
    return if (normalized.isEmpty()) this else filter { it.title.lowercase(Locale.ROOT).contains(normalized) }
}

internal class LibraryViewModel(
    private val catalog: BookCatalog,
    private val shelf: ShelfPreferencesStore,
    private val stats: ReadingStatisticsSource,
    private val collections: ReadingCollectionSource,
    initiallyExpanded: Set<String> = emptySet(),
    private val cache: LibrarySnapshotCache? = null,
    private val recentOnTop: Boolean = false,
    private val recentBook: String? = null,
    private val sortEnabled: () -> Boolean = { recentOnTop },
    private val sortMode: () -> ShelfSortMode = { ShelfSortMode.RECENT },
    private val recentBookProvider: () -> String? = { recentBook },
) : ViewModel() {
    data class State(
        val all: List<ShelfBook> = emptyList(),
        val books: List<ShelfBook> = emptyList(),
        val groups: List<BookGroup> = emptyList(),
        val rows: List<ShelfRow> = emptyList(),
        val query: String = "",
        val totalSeconds: Int = 0,
        val wordCounts: Map<String, Long> = emptyMap(),
        val expanded: Set<String> = emptySet(),
        val collectionCount: Int = 0,
        val collections: List<ReadingCollection> = emptyList(),
        val autoIgnored: Set<String> = emptySet(),
        /** 首次目录尚未读完；为 true 时不能显示“书架为空”。 */
        val loading: Boolean = true,
        val loadFailed: Boolean = false,
    )

    private val cachedSnapshot = cache?.take()
    private val initialExpanded = if (cachedSnapshot == null) {
        initiallyExpanded.toSet()
    } else {
        validExpanded(cachedSnapshot.groups, initiallyExpanded)
    }
    private val mutableState = MutableStateFlow(
        cachedSnapshot?.let {
            buildState(it, shelf.shelfQuery, initialExpanded, loading = false)
        } ?: State(query = shelf.shelfQuery, expanded = initialExpanded, loading = true),
    )
    val state = mutableState.asStateFlow()

    internal val cacheHit: Boolean = cachedSnapshot != null
    private var everLoaded = cachedSnapshot != null
    private var allNames: Set<String> = cachedSnapshot?.all?.map { it.name }?.toHashSet() ?: emptySet()
    private var lastSort = sortSettings()
    private var wordCountJob: Job? = null
    private var refreshJob: Job? = null
    private var refreshGeneration = 0L
    private var lastRefreshStartedMs = 0L
    private val catalogLoader = ShelfCatalogLoader(catalog, shelf, stats, collections)
    private val wordCountLoader = ShelfWordCountLoader(catalog)

    /**
     * 书架数据和字数缓存都走 IO 线程；有缓存时先把缓存状态交给 UI，再异步校验。
     *
     * [force] 用于蓝牙接收完成等明确的外部变更；普通 attach/onResume 会在短时间
     * 内去重，避免首帧和 onResume 连续两次全量扫描。
     */
    fun refresh(force: Boolean = false) {
        val sort = sortSettings()
        val sortChanged = sort != lastSort
        if (sortChanged) lastSort = sort
        val forceNow = force || sortChanged
        val now = System.currentTimeMillis()
        if (!forceNow && refreshJob?.isActive == true) return
        if (!forceNow && everLoaded && now - lastRefreshStartedMs < REFRESH_DEBOUNCE_MS) return
        lastRefreshStartedMs = now
        refreshJob?.cancel()
        wordCountJob?.cancel()
        val generation = ++refreshGeneration
        val current = mutableState.value
        if (!everLoaded) {
            mutableState.value = current.copy(loading = true, loadFailed = false)
        }
        refreshJob = viewModelScope.launch {
            val started = System.nanoTime()
            val loaded = try {
                withContext(Dispatchers.IO) { catalogLoader.load(sort) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w("ShelfPerf", "refresh failed ${AppLog.errorClass(error)}")
                null
            }
            if (!isActive || generation != refreshGeneration) return@launch
            if (loaded == null) {
                failRefresh()
                return@launch
            }
            publish(loaded, started)
            loadMissingWordCounts(loaded.snapshot.all, loaded.snapshot.wordCounts.keys)
        }
    }

    private fun publish(loaded: ShelfCatalogLoader.Result, started: Long) {
        val snapshot = loaded.snapshot
        val current = mutableState.value
        val query = shelf.shelfQuery
        val expanded = validExpanded(snapshot.groups, current.expanded)
        val rowsStarted = System.nanoTime()
        val next = buildState(snapshot, query, expanded, loading = false)
        val rowsMs = elapsedMs(rowsStarted)

        everLoaded = true
        allNames = snapshot.all.map { it.name }.toHashSet()
        cache?.store(snapshot)
        if (next != current) mutableState.value = next
        val timings = loaded.timings
        val cacheStats = cache?.stats()
        val lookups = (cacheStats?.hits ?: 0) + (cacheStats?.misses ?: 0)
        val hitRate = if (lookups == 0L) 0.0 else (cacheStats?.hits ?: 0).toDouble() / lookups
        AppLog.d(
            "ShelfPerf",
            "source=refresh cache_hit=$cacheHit books=${snapshot.all.size} rows=${next.rows.size} " +
                "dir_ms=${timings.directoryMs} metadata_ms=${timings.metadataMs} " +
                "wordcount_ms=${timings.wordCountMs} group_ms=${timings.groupMs} " +
                "rows_ms=$rowsMs catalog_ms=${timings.catalogMs} load_ms=${timings.totalMs} " +
                "cache_hits=${cacheStats?.hits ?: 0} cache_misses=${cacheStats?.misses ?: 0} " +
                "cache_hit_rate=$hitRate refresh_ms=${elapsedMs(started)}",
        )
    }

    private fun failRefresh() {
        val current = mutableState.value
        if (!everLoaded) {
            mutableState.value = current.copy(loading = false, loadFailed = true)
        } else if (current.loading) {
            mutableState.value = current.copy(loading = false)
        }
    }

    /** 先在后台补齐未统计过的书；加载器的批次回调再按 allNames 校验并发布。 */
    private fun loadMissingWordCounts(books: List<ShelfBook>, known: Set<String>) {
        wordCountJob?.cancel()
        val missing = books.filter { it.name !in known }.map { it.name }
        if (missing.isEmpty()) return
        wordCountJob = viewModelScope.launch {
            wordCountLoader.load(missing) { batch -> flushWordCounts(batch) }
        }
    }

    /** 批量合并字数更新，避免每算完一本就重建一次布局。 */
    private fun flushWordCounts(batch: Map<String, Long>) {
        if (batch.isEmpty()) return
        val current = mutableState.value
        val valid = HashMap<String, Long>(batch.size)
        for ((name, count) in batch) {
            if (name in allNames) valid[name] = count
        }
        if (valid.isEmpty()) return
        mutableState.value = current.copy(wordCounts = current.wordCounts + valid)
        cache?.updateWordCounts(valid)
    }

    fun applyQuery(query: String) {
        val normalized = query.trim { it <= ' ' }
        shelf.shelfQuery = normalized
        val current = mutableState.value
        if (!everLoaded) {
            mutableState.value = current.copy(query = normalized)
            return
        }
        mutableState.value = buildState(
            snapshotOf(current),
            normalized,
            current.expanded,
            current.loading,
            current.loadFailed,
        )
    }

    fun togglePin(book: ShelfBook) = updatePinned(listOf(book.name), !book.pinned)

    /** 合集行整组置顶/取消；只要有一卷置顶，点一下就是整组取消。 */
    fun togglePin(group: BookGroup) = updatePinned(group.books.map { it.name }, !group.pinned)

    /**
     * 整组置顶走一次批量事务；只有持久化确认成功后才提交本地快照和缓存。
     * 失败时不做乐观回滚，而是重新读取真实书架，避免 UI 与磁盘长期不一致。
     */
    private fun updatePinned(names: List<String>, pinned: Boolean): Boolean {
        if (names.isEmpty()) return true
        val confirmed = catalog.updatePinned(names, pinned)
        if (!confirmed) {
            AppLog.w("Shelf", "batch pin failed, reloading true state")
            refresh(force = true)
            return false
        }
        if (!everLoaded) {
            refresh(force = true)
            return true
        }
        val current = mutableState.value
        val changed = names.toHashSet()
        val books = current.all.map { book ->
            if (book.name in changed) book.copy(pinned = pinned) else book
        }
        commitLocal(books, current)
        return true
    }

    fun toggleGroup(key: String) {
        val current = mutableState.value
        if (current.groups.none { it.key == key && it.foldable }) return
        val expanded = if (key in current.expanded) {
            current.expanded - key
        } else {
            current.expanded + key
        }
        mutableState.value = current.copy(
            expanded = expanded,
            rows = if (current.query.isEmpty()) ShelfRows.build(current.groups, expanded) else current.rows,
        )
    }

    /**
     * 解散合集：自动合并写 auto-ignore，手动合集把成员逐本移出。
     * 删除书本身仍走 [delete]。
     */
    fun detach(group: BookGroup): Boolean {
        val names = group.books.mapTo(LinkedHashSet()) { it.name }
        // 手动合集：一次读取/编码/提交；自动合并：一次批量写 auto-ignore。
        val ok = if (group.manual) {
            collections.removeFromCollections(names)
        } else {
            collections.setAutoIgnored(names, true)
        }
        if (!ok) {
            AppLog.w("Shelf", "detach collection failed, reloading true state")
            refresh(force = true)
            return false
        }
        if (!everLoaded) {
            refresh(force = true)
            return true
        }
        val current = mutableState.value
        val nextCollections = if (group.manual) {
            current.collections.map { collection ->
                collection.copy(books = collection.books.filterNot { it in names })
            }.filter { it.books.isNotEmpty() }
        } else {
            current.collections
        }
        val nextIgnored = if (group.manual) current.autoIgnored else current.autoIgnored + names
        commitLocal(current.all, current, nextCollections, nextIgnored)
        return true
    }

    fun delete(name: String): Boolean {
        val deleted = catalog.deleteBook(name)
        if (!deleted) {
            refresh(force = true)
            return false
        }
        if (!everLoaded) {
            refresh(force = true)
            return true
        }
        val current = mutableState.value
        commitLocal(
            current.all.filterNot { it.name == name },
            current,
            nextWordCounts = current.wordCounts - name,
        )
        return true
    }

    /** 局部重排/重建分组：置顶、删除、解散合集共用，不重新扫描书籍目录。 */
    private fun commitLocal(
        books: List<ShelfBook>,
        base: State,
        nextCollections: List<ReadingCollection> = base.collections,
        nextIgnored: Set<String> = base.autoIgnored,
        nextWordCounts: Map<String, Long> = base.wordCounts,
    ) {
        val order = shelf.shelfOrder
        val sort = sortSettings()
        lastSort = sort
        val all = orderShelfBooks(books, order, sort.recentBook, if (sort.enabled) sort.mode else null)
        val groups = BookGrouping.group(all, nextCollections, nextIgnored)
        val snapshot = LibrarySnapshot(
            all = all,
            groups = groups,
            wordCounts = nextWordCounts,
            totalSeconds = base.totalSeconds,
            collectionCount = groups.count { it.foldable },
            collections = nextCollections,
            autoIgnored = nextIgnored,
            loadedAtMs = System.currentTimeMillis(),
        )
        everLoaded = true
        allNames = all.map { it.name }.toHashSet()
        cache?.store(snapshot)
        val expanded = validExpanded(groups, base.expanded)
        mutableState.value = buildState(snapshot, base.query, expanded, loading = false)
    }

    private fun buildState(
        snapshot: LibrarySnapshot,
        query: String,
        expanded: Set<String>,
        loading: Boolean,
        loadFailed: Boolean = false,
    ): State {
        val filtered = snapshot.all.matching(query)
        val validExpanded = validExpanded(snapshot.groups, expanded)
        val rows = if (query.isEmpty()) {
            ShelfRows.build(snapshot.groups, validExpanded)
        } else {
            ShelfRows.flatten(filtered)
        }
        return State(
            all = snapshot.all,
            books = filtered,
            groups = snapshot.groups,
            rows = rows,
            query = query,
            totalSeconds = snapshot.totalSeconds,
            wordCounts = snapshot.wordCounts,
            expanded = validExpanded,
            collectionCount = snapshot.collectionCount,
            collections = snapshot.collections,
            autoIgnored = snapshot.autoIgnored,
            loading = loading,
            loadFailed = loadFailed,
        )
    }

    private fun snapshotOf(current: State): LibrarySnapshot = LibrarySnapshot(
        all = current.all,
        groups = current.groups,
        wordCounts = current.wordCounts,
        totalSeconds = current.totalSeconds,
        collectionCount = current.collectionCount,
        collections = current.collections,
        autoIgnored = current.autoIgnored,
        loadedAtMs = 0L,
    )

    private fun validExpanded(groups: List<BookGroup>, expanded: Set<String>): LinkedHashSet<String> {
        if (expanded.isEmpty()) return LinkedHashSet()
        val foldable = groups.asSequence().filter { it.foldable }.map { it.key }.toHashSet()
        return expanded.filterTo(LinkedHashSet()) { it in foldable }
    }

    /**
     * 每次刷新/局部重排都从宿主读取最新设置；设置页开关或模式变化后无需重建
     * ViewModel，下一次 refresh() 会通过 lastSort 比较强制重排。
     */
    private fun sortSettings(): ShelfSortSettings {
        if (!sortEnabled()) return ShelfSortSettings(false, ShelfSortMode.RECENT, null)
        val mode = sortMode()
        return ShelfSortSettings(
            enabled = true,
            mode = mode,
            recentBook = if (mode == ShelfSortMode.RECENT) recentBookProvider() else null,
        )
    }

    private companion object {
        const val REFRESH_DEBOUNCE_MS = 500L
    }
}

internal class ShelfSearchViewModel(private val books: List<ShelfBook>, initialQuery: String) : ViewModel() {
    data class State(val total: Int, val query: String, val matches: List<ShelfBook>)

    private val mutableState = MutableStateFlow(State(books.size, "", emptyList()))
    val state = mutableState.asStateFlow()

    init { search(initialQuery) }

    fun search(query: String) {
        val trimmed = query.trim { it <= ' ' }
        mutableState.value = State(books.size, trimmed, if (trimmed.isEmpty()) emptyList() else books.matching(trimmed))
    }
}

internal class BookDetailsViewModel(
    private val catalog: BookCatalog,
    private val collections: ReadingCollectionSource,
    private val name: String,
) : ViewModel() {
    data class State(
        val epubTitle: String? = null,
        val size: Long = 0,
        val wordCount: Long? = null,
        val wordCountPending: Boolean = false,
        val seconds: Int = 0,
        val collectionName: String? = null,
        val collectionCount: Int = 0,
        val pinned: Boolean = false,
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun load() = viewModelScope.launch {
        val base = withContext(Dispatchers.IO) {
            val size = catalog.bookSize(name)
            val title = if (name.endsWith(".epub", ignoreCase = true)) {
                try {
                    catalog.epubTitleSuspend(name)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } else null
            val count = catalog.cachedWordCount(name)
            val collection = collections.collectionOf(name)
            val pinned = catalog.books().firstOrNull { it.name == name }?.pinned == true
            State(
                epubTitle = title,
                size = size,
                wordCount = count,
                wordCountPending = count == null,
                seconds = catalog.bookSeconds(name),
                collectionName = collection?.name,
                collectionCount = collection?.books?.size ?: 0,
                pinned = pinned,
            )
        }
        mutableState.value = base
        if (base.wordCount == null) {
            val counted = try {
                withTimeoutOrNull(WORD_COUNT_TIMEOUT_MS) {
                    catalog.countWordsSuspend(name)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            mutableState.value = mutableState.value.copy(wordCount = counted, wordCountPending = false)
        }
    }

    fun delete() = catalog.deleteBook(name)

    /** 长按书架进入详情后的置顶入口；写回失败时不改本地状态。 */
    fun togglePin(): Boolean {
        val next = !state.value.pinned
        if (!catalog.updatePinned(listOf(name), next)) return false
        mutableState.value = state.value.copy(pinned = next)
        return true
    }

    private companion object {
        const val WORD_COUNT_TIMEOUT_MS = 20_000L
    }
}
