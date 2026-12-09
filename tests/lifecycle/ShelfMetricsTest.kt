package com.dsh.watchreader.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfMetricsTest {
    @Test fun mapsTouchYToRowAcrossScroll() {
        assertEquals(0, ShelfMetrics.indexAt(110f, 100f, 500f, 50f, 0, 5))
        assertEquals(3, ShelfMetrics.indexAt(210f, 100f, 500f, 50f, 50, 5))
        assertEquals(-1, ShelfMetrics.indexAt(90f, 100f, 500f, 50f, 0, 5))
        assertEquals(-1, ShelfMetrics.indexAt(210f, 100f, 500f, 50f, 0, 2))
    }

    @Test fun maxScrollKeepsLastRowReachable() {
        assertEquals(0, ShelfMetrics.maxScroll(0, 50f, 100f, 500f, 600))
        assertEquals(275, ShelfMetrics.maxScroll(10, 50f, 100f, 500f, 600))
        assertEquals(525, ShelfMetrics.maxScroll(10, 50f, 100f, 500f, 100))
    }

    @Test fun clampHandlesUnmeasuredAndSmallViewports() {
        assertEquals(30, ShelfMetrics.clamp(30, 10, 50f, 100f, 500f, 0))
        assertEquals(30, ShelfMetrics.clamp(30, 10, 50f, 500f, 100f, 600))
        assertEquals(275, ShelfMetrics.clamp(999, 10, 50f, 100f, 500f, 600))
    }
}
