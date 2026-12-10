package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ShelfPreferencesStore
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingStatisticsSource
import com.dsh.watchreader.repository.ShelfBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

internal val ShelfBook.title: String
    get() = name.lastIndexOf('.').let { if (it > 0) name.substring(0, it) else name }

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
    )

    private val mutableState = MutableStateFlow(
        State(query = shelf.shelfQuery, expanded = initiallyExpanded.toSet()),
    )
    val state = mutableState.asStateFlow()
    private var wordCountJob: Job? = null
    private var refreshJob: Job? = null

    private class Snapshot(
        val all: List<ShelfBook>,
        val cached: Map<String, Long>,
        val totalSeconds: Int,
        val groups: List<BookGroup>,
    )

    /**
     * 书架数据和字数缓存都走 IO 线程。
     *
     * 合集分组也在这里完成：手动合集和自动合并的结果与统计页共用
     * [BookGrouping]，书架只额外按自己的顺序组装行。
     */
    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val order = shelf.shelfOrder
                val ranks = order.withIndex().associate { (rank, name) -> name to rank }
                val all = catalog.books().sortedWith(compareByDescending<ShelfBook> { it.pinned }
                    .thenBy { ranks[it.name] ?: Int.MAX_VALUE })
                val present = all.mapTo(linkedSetOf()) { it.name }
                val updatedOrder = order.filter { it in present } + present.filter { it !in ranks }
                if (updatedOrder != order) shelf.shelfOrder = updatedOrder
                val cached = all.mapNotNull { book ->
                    catalog.cachedWordCount(book.name)?.let { book.name to it }
                }.toMap()
                Snapshot(
                    all = all,
                    cached = cached,
                    totalSeconds = stats.totalSeconds(),
                    groups = BookGrouping.group(all, collections.collections(), collections.autoIgnored()),
                )
            }
            if (!isActive) return@launch
            val query = shelf.shelfQuery
            val filtered = snapshot.all.matching(query)
            val expanded = mutableState.value.expanded
                .filterTo(LinkedHashSet()) { key -> snapshot.groups.any { it.key == key && it.foldable } }
            mutableState.value = State(
                all = snapshot.all,
                books = filtered,
                groups = snapshot.groups,
                rows = if (query.isEmpty()) {
                    ShelfRows.build(snapshot.groups, expanded)
                } else {
                    ShelfRows.flatten(filtered)
                },
                query = query,
                totalSeconds = snapshot.totalSeconds,
                wordCounts = snapshot.cached,
                expanded = expanded,
                collectionCount = snapshot.groups.count { it.foldable },
            )
            loadMissingWordCounts(snapshot.all, snapshot.cached.keys)
        }
    }

    /** 先在后台补齐未统计过的书；每本限时，避免大 EPUB 卡住。 */
    private fun loadMissingWordCounts(books: List<ShelfBook>, known: Set<String>) {
        wordCountJob?.cancel()
        val missing = books.filter { it.name !in known }
        if (missing.isEmpty()) return
        wordCountJob = viewModelScope.launch {
            for (book in missing) {
                val counted = try {
                    withTimeoutOrNull(WORD_COUNT_TIMEOUT_MS) {
                        runInterruptible(Dispatchers.IO) { catalog.countWords(book.name) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                val count = counted ?: continue
                val current = mutableState.value
                if (current.all.none { it.name == book.name }) continue
                mutableState.value = current.copy(wordCounts = current.wordCounts + (book.name to count))
            }
        }
    }

    fun applyQuery(query: String) {
        shelf.shelfQuery = query.trim { it <= ' ' }
        refresh()
    }

    fun togglePin(book: ShelfBook) {
        catalog.setPinned(book.name, !book.pinned)
        refresh()
    }

    /** 合集行整组置顶/取消；只要有一卷置顶，点一下就是整组取消。 */
    fun togglePin(group: BookGroup) {
        val pinned = !group.pinned
        for (book in group.books) catalog.setPinned(book.name, pinned)
        refresh()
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
        val ok = if (group.manual) {
            group.books.fold(true) { result, book -> collections.assign(book.name, null) && result }
        } else {
            for (book in group.books) collections.setAutoIgnored(book.name, true)
            true
        }
        refresh()
        return ok
    }

    fun delete(name: String): Boolean = catalog.deleteBook(name).also { refresh() }

    private companion object {
        const val WORD_COUNT_TIMEOUT_MS = 20_000L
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
        val size: Long = 0L,
        val wordCount: Long? = null,
        val wordCountPending: Boolean = false,
        val seconds: Int = 0,
        val collectionName: String? = null,
        val collectionCount: Int = 0,
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun load() = viewModelScope.launch {
        val base = withContext(Dispatchers.IO) {
            val size = catalog.bookSize(name)
            val title = if (name.endsWith(".epub", ignoreCase = true)) {
                try {
                    catalog.epubTitle(name)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } else null
            val count = catalog.cachedWordCount(name)
            val collection = collections.collectionOf(name)
            State(
                epubTitle = title,
                size = size,
                wordCount = count,
                wordCountPending = count == null,
                seconds = catalog.bookSeconds(name),
                collectionName = collection?.name,
                collectionCount = collection?.books?.size ?: 0,
            )
        }
        mutableState.value = base
        if (base.wordCount == null) {
            val counted = try {
                withTimeoutOrNull(WORD_COUNT_TIMEOUT_MS) {
                    runInterruptible(Dispatchers.IO) { catalog.countWords(name) }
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

    private companion object {
        const val WORD_COUNT_TIMEOUT_MS = 20_000L
    }
}
