package com.dsh.watchreader.repository

import com.dsh.watchreader.data.ReadingDays
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore

/** 阅读统计仓储：只暴露统计查询，所有写入由统计 Store 协调。 */
internal class ReadingStatsRepository(
    private val store: ReadingStatisticsStore,
) : ReadingStatisticsSource {
    override fun totalSeconds() = store.totalSeconds()
    override fun weekSecondsByDay() = store.weekSecondsByDay()
    override fun weekSecondsByDay(weekOffset: Int) = store.weekSecondsByDay(weekOffset)
    override fun todayIndex() = ReadingDays.todayIndex()
    override fun dayBookStats() = store.dayBookStats()
    override fun bookIdFor(book: String): String? = store.bookIdFor(book)
}
