package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.Book
import com.dsh.watchreader.data.preferences.DayBookReading
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingStatisticsSource
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.repository.ShelfCollectionsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingStatsViewModelTest {
    private val stats = FakeStats()
    private val model = ReadingStatsViewModel(FakeCatalog(), stats, FakeCollections())

    @Test
    fun refreshAndShiftWeekKeepTrueToday() {
        stats.weeks[0] = listOf(10, 20, 30, 40, 50, 60, 70)
        stats.weeks[-1] = listOf(1, 2, 3, 4, 5, 6, 7)
        stats.todayIndex = 2

        model.refresh()
        assertEquals(0, model.state.value.weekOffset)
        assertEquals("本周", model.state.value.weekRangeLabel)
        assertEquals(30, model.state.value.today)
        assertEquals(30, model.state.value.week[2])

        model.shiftWeek(-1)
        assertEquals(-1, model.state.value.weekOffset)
        assertEquals("上周", model.state.value.weekRangeLabel)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), model.state.value.week)
        assertEquals(28, model.state.value.weekTotal)
        // 浏览上周时，第一列仍必须是真实今日。
        assertEquals(30, model.state.value.today)
    }

    @Test
    fun shiftWeekNeverMovesIntoFuture() {
        stats.weeks[0] = listOf(10, 0, 0, 0, 0, 0, 0)
        model.refresh()

        model.shiftWeek(1)
        assertEquals(0, model.state.value.weekOffset)

        model.shiftWeek(-1)
        assertEquals(-1, model.state.value.weekOffset)
        model.shiftWeek(-1)
        assertEquals(-2, model.state.value.weekOffset)
        model.shiftWeek(1)
        assertEquals(-1, model.state.value.weekOffset)
        model.shiftWeek(1)
        assertEquals(0, model.state.value.weekOffset)
        model.shiftWeek(1)
        assertEquals(0, model.state.value.weekOffset)
    }

    @Test
    fun selectDayTogglesAndCoerces() {
        model.refresh()

        model.selectDay(2)
        assertEquals(2, model.state.value.selectedDayIndex)
        model.selectDay(4)
        assertEquals(4, model.state.value.selectedDayIndex)
        model.selectDay(4)
        assertNull(model.state.value.selectedDayIndex)

        model.selectDay(99)
        assertEquals(6, model.state.value.selectedDayIndex)
        model.selectDay(-3)
        assertEquals(0, model.state.value.selectedDayIndex)
        model.selectDay(null)
        assertNull(model.state.value.selectedDayIndex)
    }

    @Test
    fun shiftWeekClearsSelection() {
        model.refresh()
        model.selectDay(3)

        model.shiftWeek(-1)

        assertNull(model.state.value.selectedDayIndex)
    }

    @Test
    fun refreshPreservesWeekOffsetAndSelection() {
        stats.weeks[0] = listOf(10, 20, 30, 40, 50, 60, 70)
        stats.weeks[-1] = listOf(1, 2, 3, 4, 5, 6, 7)
        stats.todayIndex = 1
        model.refresh()
        model.shiftWeek(-1)
        model.selectDay(3)

        stats.weeks[0] = listOf(11, 22, 33, 44, 55, 66, 77)
        model.refresh()

        assertEquals(-1, model.state.value.weekOffset)
        assertEquals(3, model.state.value.selectedDayIndex)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), model.state.value.week)
        assertEquals(22, model.state.value.today)
    }

    @Test
    fun filterCyclesOnVisibleRowsWithoutChangingTotals() {
        val books = listOf(
            ShelfBook("在读", false, com.dsh.watchreader.repository.ReadingProgress(0, 0, 50, "", 0), 30),
            ShelfBook("读完", false, com.dsh.watchreader.repository.ReadingProgress(0, 0, 100, "", 0), 40),
        )
        val filtered = ReadingStatsViewModel(FakeCatalog(books), stats, FakeCollections())
        stats.weeks[0] = listOf(10, 0, 0, 0, 0, 0, 0)
        filtered.refresh()

        assertEquals(StatsFilter.ALL, filtered.state.value.filter)
        assertEquals(2, filtered.state.value.visibleRows.size)
        assertEquals(2, filtered.state.value.bookCount)
        assertEquals(1, filtered.state.value.readCount)
        assertEquals(10, filtered.state.value.weekTotal)
        assertEquals(100, filtered.state.value.total)

        filtered.cycleFilter()
        assertEquals(StatsFilter.READING, filtered.state.value.filter)
        assertEquals(listOf("在读"), filtered.state.value.visibleRows.map { it.title })
        // 顶部汇总读未过滤数据，不随筛选跳变。
        assertEquals(2, filtered.state.value.bookCount)
        assertEquals(1, filtered.state.value.readCount)
        assertEquals(10, filtered.state.value.weekTotal)

        filtered.cycleFilter()
        assertEquals(StatsFilter.FINISHED, filtered.state.value.filter)
        assertEquals(listOf("读完"), filtered.state.value.visibleRows.map { it.title })

        filtered.cycleFilter()
        assertEquals(StatsFilter.ALL, filtered.state.value.filter)
        assertEquals(2, filtered.state.value.visibleRows.size)

        filtered.cycleFilter()
        filtered.refresh()
        assertEquals(StatsFilter.READING, filtered.state.value.filter)
        assertEquals(1, filtered.state.value.visibleRows.size)
    }

    private class FakeStats : ReadingStatisticsSource {
        var todayIndex = 2
        val weeks = mutableMapOf(
            0 to List(7) { 0 },
            -1 to List(7) { 0 },
        )

        override fun totalSeconds() = 100
        override fun weekSecondsByDay(): List<Int> = weeks[0] ?: List(7) { 0 }
        override fun weekSecondsByDay(weekOffset: Int): List<Int> = weeks[weekOffset] ?: List(7) { 0 }
        override fun todayIndex(): Int = todayIndex
        override fun dayBookStats(): List<DayBookReading> = emptyList()
    }

    private class FakeCatalog(private val books: List<ShelfBook> = emptyList()) : BookCatalog {
        override fun bookExists(name: String) = false
        override fun bookSize(name: String) = 0L
        override fun epubTitle(name: String): String? = null
        override fun books(): List<ShelfBook> = books
        override fun setPinned(name: String, pinned: Boolean) = Unit
        override fun deleteBook(name: String): Boolean = false
        override fun openBook(name: String): Book = throw UnsupportedOperationException()
        override fun cachedWordCount(name: String): Long? = null
        override fun countWords(name: String): Long? = null
        override fun cacheWordCount(name: String, count: Long) = Unit
        override fun bookSeconds(name: String) = 0
    }

    private class FakeCollections : ReadingCollectionSource {
        override fun collections(): List<ReadingCollection> = emptyList()
        override fun collectionOf(book: String): ReadingCollection? = null
        override fun assign(book: String, collection: String?): Boolean = true
        override fun autoIgnored(): Set<String> = emptySet()
        override fun setAutoIgnored(book: String, ignored: Boolean) = Unit
        override fun snapshot(): ShelfCollectionsSnapshot = ShelfCollectionsSnapshot(emptyList(), emptySet())
    }
}
