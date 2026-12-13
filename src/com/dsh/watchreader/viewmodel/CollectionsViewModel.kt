package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.flow.asStateFlow
import androidx.lifecycle.ViewModel
import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ShelfBook
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 书详情 →「归入合集」页的数据。
 *
 * 除了手动合集列表，还会判断这本书是否已经处在自动合并的系列里，用于提示与
 * 提供「不参与自动合并」的开关（自动合并误判时的退路）。
 */
internal class CollectionsViewModel(
    private val catalog: BookCatalog,
    private val collections: ReadingCollectionSource,
    private val book: String,
) : ViewModel() {
    data class State(
        val groups: List<ReadingCollection> = emptyList(),
        val current: String? = null,
        val autoIgnored: Boolean = false,
        val autoCount: Int = 0,
        val suggestion: String = "",
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun refresh() {
        val all = catalog.books()
        val autoCount = autoGroup(all)?.books?.size ?: 0
        val groups = collections.collections()
            .map { group -> group.copy(books = group.books.filter { name -> all.any { it.name == name } }) }
            .filter { it.books.isNotEmpty() }
        mutableState.value = State(
            groups = groups,
            current = groups.firstOrNull { book in it.books }?.name,
            autoIgnored = book in collections.autoIgnored(),
            autoCount = autoCount,
            suggestion = SeriesTitle.of(book).title,
        )
    }

    /**
     * 归入合集。若是新建合集且这本书正被自动合并，会把同一系列的分卷一起归入，
     * 避免统计页出现「手动合集 1 卷 + 同名自动合集 N 卷」两行。
     */
    fun assign(collection: String?): Boolean {
        val existed = collection != null && state.value.groups.any { it.name.equals(collection, ignoreCase = true) }
        val targets = when {
            collection == null -> listOf(book)
            existed -> listOf(book)
            else -> autoSiblings().ifEmpty { listOf(book) }
        }
        var ok = true
        for (target in targets) {
            if (!collections.assign(target, collection)) ok = false
        }
        refresh()
        return ok
    }

    /**
     * 自动合集判定只留一份：[BookGrouping] 决定谁算一个系列（卷号或同名），
     * 这里直接拿它的结果，避免和书架/统计页出现两套规则。
     */
    private fun autoGroup(books: List<ShelfBook>): BookGroup? {
        val snapshot = collections.snapshot()
        return BookGrouping.group(books, snapshot.collections, snapshot.autoIgnored)
            .firstOrNull { it.auto && it.books.any { member -> member.name == book } }
    }

    private fun autoSiblings(): List<String> =
        autoGroup(catalog.books())?.books?.map { it.name } ?: emptyList()

    fun setAutoIgnored(ignored: Boolean) {
        collections.setAutoIgnored(book, ignored)
        refresh()
    }
}
