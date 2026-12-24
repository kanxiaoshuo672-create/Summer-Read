package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingStatsGroupsTest {
    private fun book(name: String, seconds: Int = 0, percent: Int = 0) = ShelfBook(
        name = name,
        pinned = false,
        progress = ReadingProgress(0, 0, percent, "", 0L),
        seconds = seconds,
    )

    @Test
    fun autoMergesVolumeSuffixesIntoOneRow() {
        val rows = StatsGroups.build(
            listOf(book("星海 01.epub", 60, 100), book("星海 02.epub", 30, 0), book("别的书.epub", 10)),
            emptyList(),
            emptySet(),
        )
        assertEquals(2, rows.size)
        val group = rows.first()
        assertTrue(group.auto)
        assertEquals("星海", group.title)
        assertEquals(90, group.seconds)
        assertEquals(2, group.books.size)
        assertEquals(50, group.percent)
        assertEquals(1, group.readCount)
        assertEquals("别的书", rows[1].title)
        assertFalse(rows[1].isGroup)
    }

    @Test
    fun manualCollectionWinsAndCanHoldAnyNames() {
        val books = listOf(book("A.txt", 10, 5), book("B.epub", 20, 0), book("C 01.epub", 40, 50))
        val rows = StatsGroups.build(
            books,
            listOf(ReadingCollection("我的系列", listOf("A.txt", "B.epub"))),
            emptySet(),
        )
        val manual = rows.first { it.manual }
        assertEquals("我的系列", manual.title)
        assertEquals(30, manual.seconds)
        assertEquals(2, manual.books.size)
        // A 读了 5%、B 还没开始：合集总进度是平均值 2%，不是“打开过一本 = 50%”。
        assertEquals(2, manual.percent)
        assertEquals(0, manual.readCount)
        // C 没有第二个分卷，保持单本。
        assertTrue(rows.any { it.key == "b:C 01.epub" && !it.isGroup })
    }

    @Test
    fun onlyHundredPercentCountsAsReadVolume() {
        val rows = StatsGroups.build(
            listOf(book("A", percent = 99), book("B", percent = 100), book("C", percent = 0)),
            listOf(ReadingCollection("合集", listOf("A", "B", "C"))),
            emptySet(),
        )
        val row = rows.single()
        assertEquals(1, row.readCount)
        assertEquals(66, row.percent)
    }

    @Test
    fun mostlyFinishedCollectionDoesNotRoundUpToOneHundred() {
        val rows = StatsGroups.build(
            listOf(book("A", percent = 99), book("B", percent = 99)),
            listOf(ReadingCollection("合集", listOf("A", "B"))),
            emptySet(),
        )
        val row = rows.single()
        assertEquals(99, row.percent)
        assertEquals(0, row.readCount)
    }

    @Test
    fun ignoredBookStaysSingle() {
        val rows = StatsGroups.build(
            listOf(book("星海 01.epub", 10), book("星海 02.epub", 20)),
            emptyList(),
            setOf("星海 02.epub"),
        )
        assertEquals(2, rows.size)
        assertTrue(rows.all { !it.isGroup })
    }

    @Test
    fun duplicateImportCopiesAreNotCountedAsVolumes() {
        val rows = StatsGroups.build(
            listOf(book("书.epub", 10, 50), book("书-1.epub", 5, 50)),
            emptyList(),
            emptySet(),
        )
        assertEquals(2, rows.size)
        assertTrue(rows.none { it.isGroup })
    }

    @Test
    fun parenthesisedCopyIsNotCountedAsVolume() {
        val rows = StatsGroups.build(
            listOf(book("书.epub", 10, 50), book("书 (1).epub", 5, 50)),
            emptyList(),
            emptySet(),
        )
        assertEquals(2, rows.size)
        assertTrue(rows.none { it.isGroup })
    }

    @Test
    fun identicalTitlesWithDifferentFormatsFormOneRow() {
        // 9.3.7 改了规则：同名书（书.epub + 书.txt）现在归成一行合集。
        val rows = StatsGroups.build(listOf(book("书.epub", 1), book("书.txt", 2)), emptyList(), emptySet())
        val row = rows.single()
        assertTrue(row.isGroup)
        assertEquals("书", row.title)
        assertEquals(2, row.books.size)
    }

    @Test
    fun oneBookManualCollectionUsesItsProgress() {
        val rows = StatsGroups.build(
            listOf(book("A.txt", 10, 42)),
            listOf(ReadingCollection("只有一个", listOf("A.txt"))),
            emptySet(),
        )
        val row = rows.single()
        assertTrue(row.manual)
        assertEquals(42, row.percent)
    }


    @Test
    fun filterTreatsUnreadButTimedBooksAsReadingAndOnlyHundredAsFinished() {
        val rows = StatsGroups.build(
            listOf(
                book("刚开始.epub", seconds = 5, percent = 0),
                book("没打开.epub", seconds = 0, percent = 0),
                book("读到一半.epub", seconds = 30, percent = 50),
                book("读完了.epub", seconds = 40, percent = 100),
            ),
            emptyList(),
            emptySet(),
        )

        assertEquals(
            listOf("读到一半", "刚开始"),
            StatsGroups.filter(rows, StatsFilter.READING).map { it.title },
        )
        assertEquals(listOf("读完了"), StatsGroups.filter(rows, StatsFilter.FINISHED).map { it.title })
        assertEquals(rows, StatsGroups.filter(rows, StatsFilter.ALL))
        assertEquals(4, StatsGroups.countBooks(rows, StatsFilter.ALL))
        assertEquals(2, StatsGroups.countBooks(rows, StatsFilter.READING))
        assertEquals(1, StatsGroups.countBooks(rows, StatsFilter.FINISHED))
    }

    @Test
    fun filterKeepsOnlyMatchingVolumesAndRecalculatesGroup() {
        val rows = StatsGroups.build(
            listOf(
                book("A.epub", seconds = 5, percent = 0),
                book("B.epub", seconds = 0, percent = 0),
                book("C.epub", seconds = 30, percent = 50),
                book("D.epub", seconds = 40, percent = 100),
            ),
            listOf(ReadingCollection("合集", listOf("A.epub", "B.epub", "C.epub", "D.epub"))),
            emptySet(),
        )

        val reading = StatsGroups.filter(rows, StatsFilter.READING).single()
        assertEquals(listOf("A.epub", "C.epub"), reading.books.map { it.name })
        assertEquals(25, reading.percent)
        assertEquals(0, reading.readCount)

        val finished = StatsGroups.filter(rows, StatsFilter.FINISHED).single()
        assertEquals(listOf("D.epub"), finished.books.map { it.name })
        assertEquals(100, finished.percent)
        assertEquals(1, finished.readCount)
    }

    @Test
    fun filterDropsGroupsWithNoMatchingVolumes() {
        val rows = StatsGroups.build(
            listOf(book("A.epub", percent = 0), book("B.epub", percent = 0)),
            listOf(ReadingCollection("未读合集", listOf("A.epub", "B.epub"))),
            emptySet(),
        )

        assertTrue(StatsGroups.filter(rows, StatsFilter.READING).isEmpty())
        assertTrue(StatsGroups.filter(rows, StatsFilter.FINISHED).isEmpty())
        assertEquals(1, rows.size)
    }

    @Test
    fun missingCollectionMembersAreSkipped() {
        val rows = StatsGroups.build(
            listOf(book("A.txt", 10)),
            listOf(ReadingCollection("旧合集", listOf("已删除.epub"))),
            emptySet(),
        )
        assertEquals(1, rows.size)
        assertFalse(rows.single().isGroup)
    }
}
