package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingStatisticsSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ReadingStatsViewModel(
    private val catalog: BookCatalog,
    private val stats: ReadingStatisticsSource,
    private val collections: ReadingCollectionSource,
) : ViewModel() {
    data class State(
        val rows: List<StatsRow> = emptyList(),
        val week: List<Int> = List(7) { 0 },
        val todayIndex: Int = 0,
        val total: Int = 0,
        val expanded: Set<String> = emptySet(),
    ) {
        val today get() = week[todayIndex]
        val weekTotal get() = week.sum()
        val bookCount get() = rows.sumOf { it.books.size }
        val readCount get() = rows.sumOf { it.readCount }
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun refresh() {
        val rows = StatsGroups.build(catalog.books(), collections.collections(), collections.autoIgnored())
        val keys = rows.mapTo(HashSet()) { it.key }
        val expanded = mutableState.value.expanded.filterTo(LinkedHashSet()) { it in keys }
        mutableState.value = State(
            rows = rows,
            week = stats.weekSecondsByDay(),
            todayIndex = stats.todayIndex(),
            total = stats.totalSeconds(),
            expanded = expanded,
        )
    }

    /** 只允许展开合集行；点单本行由页面直接打开书。 */
    fun toggle(key: String) {
        val current = mutableState.value
        if (current.rows.none { it.key == key && it.isGroup }) return
        val expanded = if (key in current.expanded) {
            current.expanded - key
        } else {
            current.expanded + key
        }
        mutableState.value = current.copy(expanded = expanded)
    }
}
