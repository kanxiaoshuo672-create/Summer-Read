package com.dsh.watchreader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderGeometryTest {
    @Test
    fun metricsReserveHeaderFooterAndHorizontalPadding() {
        val metrics = ReaderGeometry.metrics(400, 400, 1f)
        assertEquals(30, metrics.padX)
        assertEquals(44, metrics.padTop)
        assertEquals(48, metrics.padBottom)
        assertEquals(340, metrics.contentW)
        assertEquals(308, metrics.contentH)
    }

    @Test
    fun metricsKeepMinimumContentOnTinyViewports() {
        val metrics = ReaderGeometry.metrics(20, 20, 1f)
        assertEquals(40, metrics.contentW)
        assertEquals(40, metrics.contentH)
    }

    @Test
    fun arcRadiusAndTitleWidthFollowTheRoundBezel() {
        assertEquals(146f, ReaderGeometry.arcRadius(400, 300, 2f), 0.001f)
        assertEquals(92f, ReaderGeometry.chapterTitleMaxWidth(100f), 0.001f)
        assertEquals(1f, ReaderGeometry.chapterTitleMaxWidth(0f), 0.001f)
    }

    @Test
    fun dragSlopAndPillHitAreaMatchTheInteractionContract() {
        assertEquals(8f, ReaderGeometry.dragSlopDp(false), 0.001f)
        assertEquals(18f, ReaderGeometry.dragSlopDp(true), 0.001f)
        assertTrue(ReaderGeometry.inPill(100f, 100f, 90f, 90f, 110f, 110f, 0f))
        assertTrue("hit slop expands the pill", ReaderGeometry.inPill(85f, 100f, 90f, 90f, 110f, 110f, 8f))
        assertFalse(ReaderGeometry.inPill(80f, 100f, 90f, 90f, 110f, 110f, 8f))
    }
}
