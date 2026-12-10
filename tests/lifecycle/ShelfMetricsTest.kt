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

    @Test fun clampHandlesUnmeasuredAndSmallViewports() {
        val offsets = uniform(10, 50f)
        assertEquals(30, ShelfMetrics.clamp(30, offsets, 100f, 500f, 0))
        assertEquals(30, ShelfMetrics.clamp(30, offsets, 500f, 100f, 600))
        assertEquals(275, ShelfMetrics.clamp(999, offsets, 100f, 500f, 600))
    }
}
