package com.dsh.watchreader.ui.library

import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.viewmodel.BookGroup
import com.dsh.watchreader.viewmodel.ShelfRow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class ShelfLayoutTest {
    private fun book(name: String) = ShelfBook(name, false, ReadingProgress(0, 0, 0, "", 0), 0)

    private fun rows(): List<ShelfRow> {
        val single = BookGroup("b:B", "B", listOf(book("B")), auto = false, manual = false)
        val group = BookGroup("a:系列", "系列", listOf(book("A 01"), book("A 02")), auto = true, manual = false)
        return listOf(
            ShelfRow("g:a:系列", group, null, child = false),
            ShelfRow("b:A 01", group, book("A 01"), child = true),
            ShelfRow("b:B", single, book("B"), child = false),
        )
    }

    @Test
    fun buildsHeightsOffsetsAndKeysInOnePass() {
        val layout = ShelfLayout.build(rows(), 98f, 54f)
        assertArrayEquals(floatArrayOf(98f, 54f, 98f), layout.heights, 0f)
        assertArrayEquals(floatArrayOf(0f, 98f, 152f, 250f), layout.offsets, 0f)
        assertEquals(listOf("g:a:系列", "b:A 01", "b:B"), layout.keys)
    }

    @Test
    fun groupHeadersCanUseTheirOwnHeight() {
        val layout = ShelfLayout.build(rows(), 72f, 48f, 98f)
        assertArrayEquals(floatArrayOf(98f, 48f, 72f), layout.heights, 0f)
        assertArrayEquals(floatArrayOf(0f, 98f, 146f, 218f), layout.offsets, 0f)
    }

    @Test
    fun cacheReusesSameRowsAndRebuildsOnlyOnConfigurationChange() {
        val cache = ShelfLayoutCache()
        val rows = rows()
        val first = cache.layout(rows, 98f, 54f)
        assertSame(first, cache.layout(rows, 98f, 54f))

        val restyled = cache.layout(rows, 100f, 54f)
        assertNotSame(first, restyled)
        assertArrayEquals(floatArrayOf(100f, 54f, 100f), restyled.heights, 0f)

        cache.clear()
        val rebuilt = cache.layout(rows, 100f, 54f)
        assertNotSame(restyled, rebuilt)
    }

    @Test
    fun newRowListWithSameContentIsStillARebuild() {
        val cache = ShelfLayoutCache()
        val first = cache.layout(rows(), 98f, 54f)
        val second = cache.layout(rows(), 98f, 54f)
        assertNotSame(first, second)
        assertEquals(first.keys, second.keys)
    }
}
