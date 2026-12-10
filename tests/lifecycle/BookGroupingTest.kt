package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookGroupingTest {
    private fun book(name: String, pinned: Boolean = false, percent: Int = 0) = ShelfBook(
        name = name,
        pinned = pinned,
        progress = ReadingProgress(0, 0, percent, "", 0L),
        seconds = 0,
    )

    @Test
    fun manualGroupWinsAndKeepsShelfOrder() {
        val books = listOf(book("A.epub"), book("B.epub"), book("C.epub"), book("D.epub"))
        val groups = BookGrouping.group(
            books,
            listOf(ReadingCollection("系列", listOf("C.epub", "A.epub"))),
            emptySet(),
        )
        assertEquals(listOf("c:系列", "b:B.epub", "b:D.epub"), groups.map { it.key })
        assertEquals(listOf("A.epub", "C.epub"), groups.first().books.map { it.name })
        assertTrue(groups.first().manual)
        assertFalse(groups.first().auto)
        assertTrue(groups.first().foldable)
    }

    @Test
    fun autoMergesVolumeSuffixesAndKeepsOrder() {
        val groups = BookGrouping.group(
            listOf(book("星海 02.epub"), book("别的.epub"), book("星海 01.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:星海", "b:别的.epub"), groups.map { it.key })
        assertEquals("星海", groups.first().title)
        assertEquals(listOf("星海 02.epub", "星海 01.epub"), groups.first().books.map { it.name })
        assertTrue(groups.first().auto)
    }

    @Test
    fun duplicateImportCopiesStaySingle() {
        val groups = BookGrouping.group(
            listOf(book("书.epub"), book("书-1.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("b:书.epub", "b:书-1.epub"), groups.map { it.key })
        assertTrue(groups.none { it.foldable })
    }

    @Test
    fun ignoredBookLeavesTheSeries() {
        val groups = BookGrouping.group(
            listOf(book("星海 01.epub"), book("星海 02.epub")),
            emptyList(),
            setOf("星海 02.epub"),
        )
        assertEquals(listOf("b:星海 01.epub", "b:星海 02.epub"), groups.map { it.key })
        assertTrue(groups.none { it.foldable })
    }

    @Test
    fun missingCollectionMembersAreSkipped() {
        val groups = BookGrouping.group(
            listOf(book("A.epub")),
            listOf(ReadingCollection("旧合集", listOf("已删除.epub"))),
            emptySet(),
        )
        assertEquals(listOf("b:A.epub"), groups.map { it.key })
    }

    @Test
    fun singleVolumeManualCollectionIsNotFoldable() {
        val groups = BookGrouping.group(
            listOf(book("A.epub")),
            listOf(ReadingCollection("只有一个", listOf("A.epub"))),
            emptySet(),
        )
        val group = groups.single()
        assertTrue(group.manual)
        assertFalse(group.foldable)
    }

    @Test
    fun pinnedMemberPinsTheWholeGroup() {
        val groups = BookGrouping.group(
            listOf(book("星海 01.epub", pinned = true), book("星海 02.epub")),
            emptyList(),
            emptySet(),
        )
        assertTrue(groups.single().pinned)
    }
}
