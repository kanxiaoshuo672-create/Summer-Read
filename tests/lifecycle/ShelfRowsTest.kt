package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfRowsTest {
    private fun book(name: String) = ShelfBook(
        name = name,
        pinned = false,
        progress = ReadingProgress(0, 0, 0, "", 0L),
        seconds = 0,
    )

    private fun group(key: String, names: List<String>, manual: Boolean = false) = BookGroup(
        key = key,
        title = "系列",
        books = names.map(::book),
        auto = !manual,
        manual = manual,
    )

    @Test
    fun collapsedGroupTakesOneRow() {
        val groups = listOf(group("a:系列", listOf("A 01", "A 02")), BookGroup("b:B", "B", listOf(book("B")), false, false))
        val rows = ShelfRows.build(groups, emptySet())
        assertEquals(listOf("g:a:系列", "b:B"), rows.map { it.key })
        assertTrue(rows.first().fold)
        assertEquals(null, rows.first().book)
    }

    @Test
    fun expandedGroupAddsCompactChildRows() {
        val groups = listOf(group("a:系列", listOf("A 01", "A 02", "A 03")))
        val rows = ShelfRows.build(groups, setOf("a:系列"))
        assertEquals(
            listOf("g:a:系列", "b:A 01", "b:A 02", "b:A 03"),
            rows.map { it.key },
        )
        assertEquals(listOf(false, true, true, true), rows.map { it.child })
        assertTrue(rows.drop(1).all { !it.fold })
    }

    @Test
    fun singleVolumeManualCollectionFallsBackToBookRow() {
        val groups = listOf(group("c:只有一个", listOf("A"), manual = true))
        val rows = ShelfRows.build(groups, emptySet())
        assertEquals(listOf("b:A"), rows.map { it.key })
        assertFalse(rows.single().fold)
        assertTrue(rows.single().group.manual)
    }

    @Test
    fun searchFlattensGroups() {
        val rows = ShelfRows.flatten(listOf(book("A 01"), book("B")))
        assertEquals(listOf("b:A 01", "b:B"), rows.map { it.key })
        assertTrue(rows.none { it.fold || it.child })
    }

    @Test
    fun anchorFindsCollapsedGroupByMemberName() {
        val groups = listOf(group("a:系列", listOf("A 01", "A 02")), BookGroup("b:B", "B", listOf(book("B")), false, false))
        val rows = ShelfRows.build(groups, emptySet())
        assertEquals(0, ShelfRows.indexOf(rows, "A 02"))
        assertEquals(1, ShelfRows.indexOf(rows, "B"))
        assertEquals(-1, ShelfRows.indexOf(rows, "已删除"))
        assertEquals(-1, ShelfRows.indexOf(rows, null))
    }
}
