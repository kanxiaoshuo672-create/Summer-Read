package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.flow.asStateFlow
import androidx.lifecycle.ViewModel
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.data.ReadingDays
import com.dsh.watchreader.repository.ReadingStatisticsSource
import kotlinx.coroutines.flow.MutableStateFlow

internal class ReadingStatsViewModel(
    private val catalog: BookCatalog,
    private val stats: ReadingStatisticsSource,
    private val collections: ReadingCollectionSource,
) : ViewModel() {
    data class State(
        /** 未过滤的全部行，供 bookCount / readCount 与汇总使用。 */
        val rows: List<StatsRow> = emptyList(),
        val filter: StatsFilter = StatsFilter.ALL,
        /** 按 [filter] 过滤后的展示行；顶部统计始终读未过滤数据。 */
        val visibleRows: List<StatsRow> = emptyList(),
        val week: List<Int> = List(7) { 0 },
        val todayIndex: Int = 0,
        val todaySeconds: Int = week.getOrElse(todayIndex) { 0 },
        val weekOffset: Int = 0,
        val weekRangeLabel: String = "本周",
        val selectedDayIndex: Int? = null,
        val total: Int = 0,
        val expanded: Set<String> = emptySet(),
    ) {
        /** 始终表示真实今日，不随浏览周切换。 */
        val today get() = todaySeconds
        val weekTotal get() = week.sum()
        val bookCount get() = rows.sumOf { it.books.size }
        val readCount get() = rows.sumOf { it.readCount }
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun refresh() {
        val current = mutableState.value
        val weekOffset = current.weekOffset.coerceAtMost(0)
        val todayIndex = stats.todayIndex()
        val rows = StatsGroups.build(catalog.books(), collections.collections(), collections.autoIgnored())
        val visible = StatsGroups.filter(rows, current.filter)
        val keys = visible.mapTo(HashSet()) { it.key }
        val expanded = current.expanded.filterTo(LinkedHashSet()) { it in keys }
        mutableState.value = State(
            rows = rows,
            filter = current.filter,
            visibleRows = visible,
            week = weekOf(weekOffset),
            todayIndex = todayIndex,
            todaySeconds = weekOf(0).getOrElse(todayIndex) { 0 },
            weekOffset = weekOffset,
            weekRangeLabel = ReadingDays.weekRangeLabel(weekOffset),
            selectedDayIndex = current.selectedDayIndex,
            total = stats.totalSeconds(),
            expanded = expanded,
        )
    }

    /** 全部 → 在读 → 读完 → 全部；筛选只影响列表，不影响顶部三列汇总。 */
    fun cycleFilter() {
        val current = mutableState.value
        val next = when (current.filter) {
            StatsFilter.ALL -> StatsFilter.READING
            StatsFilter.READING -> StatsFilter.FINISHED
            StatsFilter.FINISHED -> StatsFilter.ALL
        }
        val visible = StatsGroups.filter(current.rows, next)
        val keys = visible.mapTo(HashSet()) { it.key }
        mutableState.value = current.copy(
            filter = next,
            visibleRows = visible,
            expanded = current.expanded.filterTo(LinkedHashSet()) { it in keys },
        )
    }

    /** 0 为本周，负数向历史周；不允许滑到未来。 */
    fun shiftWeek(delta: Int) {
        val current = mutableState.value
        val next = (current.weekOffset + delta).coerceAtMost(0)
        if (next == current.weekOffset) return
        mutableState.value = current.copy(
            week = weekOf(next),
            weekOffset = next,
            weekRangeLabel = ReadingDays.weekRangeLabel(next),
            selectedDayIndex = null,
        )
    }

    /** 点同一根已选中的柱子取消选中；null 直接清空。 */
    fun selectDay(index: Int?) {
        val current = mutableState.value
        if (index == null) {
            mutableState.value = current.copy(selectedDayIndex = null)
            return
        }
        val target = index.coerceIn(0, 6)
        mutableState.value = current.copy(
            selectedDayIndex = if (current.selectedDayIndex == target) null else target,
        )
    }

    private fun weekOf(offset: Int): List<Int> {
        val source = stats.weekSecondsByDay(offset)
        return List(7) { source.getOrElse(it) { 0 } }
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
