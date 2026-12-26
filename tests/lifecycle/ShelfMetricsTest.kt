package com.dsh.watchreader.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfMetricsTest {
    private fun uniform(count: Int, height: Float) = ShelfMetrics.offsets(FloatArray(count) { height })

    @Test fun mapsTouchYToRowAcrossScroll() {
        val offsets = uniform(5, 50f)
        assertEquals(0, ShelfMetrics.indexAt(110f, 100f, 500f, offsets, 0))
        assertEquals(3, ShelfMetrics.indexAt(210f, 100f, 500f, offsets, 50))
        assertEquals(-1, ShelfMetrics.indexAt(90f, 100f, 500f, offsets, 0))
        assertEquals(-1, ShelfMetrics.indexAt(210f, 100f, 500f, uniform(2, 50f), 0))
    }

    @Test fun mixedHeightsHitTheCorrectRow() {
        // 合集头 98 + 两个分卷 54，共 206。
        val offsets = ShelfMetrics.offsets(floatArrayOf(98f, 54f, 54f))
        assertEquals(0, ShelfMetrics.indexAt(100f, 83f, 500f, offsets, 0))
        assertEquals(1, ShelfMetrics.indexAt(100f, 83f, 500f, offsets, 100))
        assertEquals(2, ShelfMetrics.indexAt(100f, 83f, 500f, offsets, 160))
        assertEquals(-1, ShelfMetrics.indexAt(100f, 83f, 500f, offsets, 260))
    }

    @Test fun maxScrollKeepsLastRowReachable() {
        assertEquals(0, ShelfMetrics.maxScroll(ShelfMetrics.offsets(FloatArray(0)), 100f, 500f, 600))
        assertEquals(275, ShelfMetrics.maxScroll(uniform(10, 50f), 100f, 500f, 600))
        assertEquals(525, ShelfMetrics.maxScroll(uniform(10, 50f), 100f, 500f, 100))
        assertEquals(229, ShelfMetrics.maxScroll(ShelfMetrics.offsets(floatArrayOf(98f, 54f, 54f)), 100f, 500f, 100))
    }

    @Test fun indexAtSkipsTheTrailingGapBetweenCards() {
        val offsets = ShelfMetrics.offsets(floatArrayOf(100f, 100f))
        assertEquals(0, ShelfMetrics.indexAt(94f, 0f, 1000f, offsets, 0, gap = 5f))
        assertEquals(-1, ShelfMetrics.indexAt(95f, 0f, 1000f, offsets, 0, gap = 5f))
        assertEquals(-1, ShelfMetrics.indexAt(99f, 0f, 1000f, offsets, 0, gap = 5f))
        assertEquals(1, ShelfMetrics.indexAt(100f, 0f, 1000f, offsets, 0, gap = 5f))
        assertEquals(1, ShelfMetrics.indexAt(194f, 0f, 1000f, offsets, 0, gap = 5f))
        assertEquals(-1, ShelfMetrics.indexAt(195f, 0f, 1000f, offsets, 0, gap = 5f))
        // 不传 gap 时保持旧的连续槽位语义。
        assertEquals(0, ShelfMetrics.indexAt(95f, 0f, 1000f, offsets, 0))
    }

    @Test fun indexAtCanUsePerRowGapMetadata() {
        val offsets = ShelfMetrics.offsets(floatArrayOf(100f, 50f, 50f))
        val gaps = floatArrayOf(2.5f, 2.5f, 7f)
        assertEquals(0, ShelfMetrics.indexAt(97.4f, 0f, 1000f, offsets, 0, gaps = gaps))
        assertEquals(-1, ShelfMetrics.indexAt(98f, 0f, 1000f, offsets, 0, gaps = gaps))
        assertEquals(1, ShelfMetrics.indexAt(100f, 0f, 1000f, offsets, 0, gaps = gaps))
        assertEquals(-1, ShelfMetrics.indexAt(148f, 0f, 1000f, offsets, 0, gaps = gaps))
        assertEquals(2, ShelfMetrics.indexAt(150f, 0f, 1000f, offsets, 0, gaps = gaps))
        assertEquals(-1, ShelfMetrics.indexAt(194f, 0f, 1000f, offsets, 0, gaps = gaps))
    }

    @Test fun clampHandlesUnmeasuredAndSmallViewports() {
        val offsets = uniform(10, 50f)
        assertEquals(30, ShelfMetrics.clamp(30, offsets, 100f, 500f, 0))
        assertEquals(30, ShelfMetrics.clamp(30, offsets, 500f, 100f, 600))
        assertEquals(275, ShelfMetrics.clamp(999, offsets, 100f, 500f, 600))
    }

    @Test fun visibleRangeFindsOnlyRowsCoveringViewport() {
        val offsets = uniform(100, 50f)
        assertEquals(0..3, ShelfMetrics.visibleRange(offsets, 0, 100f, 300f))
        assertEquals(2..6, ShelfMetrics.visibleRange(offsets, 120, 100f, 300f))
        assertEquals(97..99, ShelfMetrics.visibleRange(offsets, 4_880, 100f, 300f))
    }

    @Test fun visibleRangeHandlesEmptySingleRowAndBoundary() {
        assertEquals(IntRange.EMPTY, ShelfMetrics.visibleRange(FloatArray(0), 0, 100f, 300f))
        assertEquals(IntRange.EMPTY, ShelfMetrics.visibleRange(floatArrayOf(0f, 40f), 0, 300f, 100f))
        assertEquals(0..0, ShelfMetrics.visibleRange(floatArrayOf(0f, 40f), 0, 100f, 300f))
        // 行顶恰好等于列表底部时不参与绘制，避免多算一行。
        assertEquals(0..1, ShelfMetrics.visibleRange(uniform(3, 100f), 0, 100f, 300f))
        assertEquals(IntRange.EMPTY, ShelfMetrics.visibleRange(uniform(3, 100f), 300, 100f, 300f))
    }

    @Test fun visibleRangeHandlesMixedHeightsAndGroupRows() {
        // 合集头 98 + 三个分卷 54，共 260；视口高 200。
        val offsets = ShelfMetrics.offsets(floatArrayOf(98f, 54f, 54f, 54f))
        assertEquals(0..2, ShelfMetrics.visibleRange(offsets, 0, 100f, 300f))
        assertEquals(1..3, ShelfMetrics.visibleRange(offsets, 98, 100f, 300f))
        assertEquals(IntRange.EMPTY, ShelfMetrics.visibleRange(offsets, 260, 100f, 300f))
    }
}
