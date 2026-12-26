package com.dsh.watchreader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderGeometryTest {
    @Test
    fun metricsReserveHeaderFooterAndKeepFourCornersInsideRoundScreen() {
        val metrics = ReaderGeometry.metrics(400, 400, 1f)
        assertEquals(30, metrics.padX)
        assertTrue("top padding must clear the arc", metrics.padTop >= 44)
        assertTrue("bottom padding must clear the arc", metrics.padBottom >= 48)
        assertEquals(340, metrics.contentW)
        assertTrue(metrics.contentH in 150..308)
        assertTrue(
            "content corners ${metrics.cornerRadius} must stay inside ${metrics.safeRadius}",
            metrics.cornerRadius <= metrics.safeRadius + 0.01f,
        )
    }

    @Test
    fun everyWatchDpiKeepsContentInsideThe466Circle() {
        for (unit in listOf(1.0f, 1.08f, 1.2f, 1.32f)) {
            val metrics = ReaderGeometry.metrics(466, 466, unit)
            assertTrue("unit=$unit padX=${metrics.padX}", metrics.padX > 0)
            assertTrue("unit=$unit content", metrics.contentW > 0 && metrics.contentH > 0)
            assertTrue(
                "unit=$unit corner=${metrics.cornerRadius} safe=${metrics.safeRadius}",
                metrics.cornerRadius <= metrics.safeRadius + 0.01f,
            )
        }
    }

    @Test
    fun metricsKeepMinimumContentOnTinyViewports() {
        val metrics = ReaderGeometry.metrics(20, 20, 1f)
        assertEquals(40, metrics.contentW)
        assertEquals(40, metrics.contentH)
    }

    @Test
    fun cornersUseAbsoluteDistanceForAsymmetricContent() {
        // 圆心上方的不对称内容：旧实现 max(0, y - centerY) 会漏掉上边两个角。
        val corner = ReaderGeometry.cornerDistance(40f, 60f, 10f, 20f, 50f, 50f)
        assertEquals(41.231f, corner, 0.01f)
        val metrics = ReaderGeometry.metrics(466, 466, 2f)
        assertTrue(metrics.cornerRadius <= metrics.safeRadius + 0.01f)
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
