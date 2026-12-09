package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingStatisticsSource
import com.dsh.watchreader.repository.ShelfBook
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ReadingStatsViewModel(
    private val catalog: BookCatalog,
    private val stats: ReadingStatisticsSource,
) : ViewModel() {
    data class State(
        val rows: List<ShelfBook> = emptyList(),
        val week: List<Int> = List(7) { 0 },
        val todayIndex: Int = 0,
        val total: Int = 0,
    ) {
        val today get() = week[todayIndex]
        val weekTotal get() = week.sum()
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun refresh() {
        mutableState.value = State(
            catalog.books().sortedByDescending { it.seconds }, stats.weekSecondsByDay(),
            stats.todayIndex(), stats.totalSeconds(),
        )
    }
}
