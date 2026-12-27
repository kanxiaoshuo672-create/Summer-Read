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
    fun groupedRowsUseCompactInnerGapAndKeepOuterCardGap() {
        val group = BookGroup("a:系列", "系列", listOf(book("A 01"), book("A 02")), auto = true, manual = false)
        val rows = listOf(
            ShelfRow("g:a:系列", group, null, child = false, childCount = 2),
            ShelfRow("b:A 01", group, book("A 01"), child = true, childIndex = 0, childCount = 2),
            ShelfRow("b:A 02", group, book("A 02"), child = true, childIndex = 1, childCount = 2, isLastChild = true),
        )
        val layout = ShelfLayout.build(rows, 72f, 48f, 98f, cardGap = 7f, groupGap = 2.5f)
        assertArrayEquals(floatArrayOf(100.5f, 50.5f, 55f), layout.heights, 0.001f)
        assertArrayEquals(floatArrayOf(2.5f, 2.5f, 7f), layout.gaps, 0.001f)
    }

    @Test
    fun expandAnimationInterpolatesChildHeightsAndInnerGap() {
        val group = BookGroup("a:系列", "系列", listOf(book("A 01"), book("A 02")), auto = true, manual = false)
        val rows = listOf(
            ShelfRow("g:a:系列", group, null, child = false, childCount = 2),
            ShelfRow("b:A 01", group, book("A 01"), child = true, childIndex = 0, childCount = 2),
            ShelfRow("b:A 02", group, book("A 02"), child = true, childIndex = 1, childCount = 2, isLastChild = true),
        )
        val layout = ShelfLayout.build(
            rows, 72f, 48f, 98f, cardGap = 7f, groupGap = 2.5f,
            expandKey = "a:系列", expandProgress = 0.5f,
        )
        // 头部缝隙 7→2.5 的中点；分卷高度按各自完整槽位减半。
        assertArrayEquals(floatArrayOf(102.75f, 25.25f, 27.5f), layout.heights, 0.001f)
        assertArrayEquals(floatArrayOf(4.75f, 1.25f, 3.5f), layout.gaps, 0.001f)
    }

    @Test
    fun expandProgressUpdateReusesArraysAndKeepsGeometryInSync() {
        val group = BookGroup("a:系列", "系列", listOf(book("A 01"), book("A 02")), auto = true, manual = false)
        val rows = listOf(
            ShelfRow("g:a:系列", group, null, child = false, childCount = 2),
            ShelfRow("b:A 01", group, book("A 01"), child = true, childIndex = 0, childCount = 2),
            ShelfRow("b:A 02", group, book("A 02"), child = true, childIndex = 1, childCount = 2, isLastChild = true),
        )
        val cache = ShelfLayoutCache()
        val full = cache.layout(rows, 72f, 48f, 98f, cardGap = 7f, groupGap = 2.5f, expandKey = "a:系列", expandProgress = 1f)
        val heights = full.heights
        val gaps = full.gaps
        val offsets = full.offsets
        val keys = full.keys

        val half = cache.layout(rows, 72f, 48f, 98f, cardGap = 7f, groupGap = 2.5f, expandKey = "a:系列", expandProgress = 0.5f)
        assertSame(full, half)
        assertSame(heights, half.heights)
        assertSame(gaps, half.gaps)
        assertSame(offsets, half.offsets)
        assertSame(keys, half.keys)
        assertEquals(1L, cache.builds)
        assertArrayEquals(floatArrayOf(102.75f, 25.25f, 27.5f), half.heights, 0.001f)
        assertArrayEquals(floatArrayOf(4.75f, 1.25f, 3.5f), half.gaps, 0.001f)
        assertArrayEquals(floatArrayOf(0f, 102.75f, 128f, 155.5f), half.offsets, 0.001f)

        val collapsed = cache.layout(rows, 72f, 48f, 98f, cardGap = 7f, groupGap = 2.5f)
        assertSame(full, collapsed)
        assertEquals(1L, cache.builds)
        val expected = ShelfLayout.build(rows, 72f, 48f, 98f, cardGap = 7f, groupGap = 2.5f)
        assertArrayEquals(expected.heights, collapsed.heights, 0.001f)
        assertArrayEquals(expected.gaps, collapsed.gaps, 0.001f)
        assertArrayEquals(expected.offsets, collapsed.offsets, 0.001f)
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
