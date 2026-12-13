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
