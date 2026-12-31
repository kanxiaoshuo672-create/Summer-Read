package com.dsh.watchreader.ui.reader

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterScrubGeometryTest {
    private val unit = 2f
    private val width = 466
    private val height = 466
    private val listTop = 116f
    private val listBottom = 406f
    private val rowH = 108f

    private fun metrics(
        count: Int = 100,
        scroll: Int = 0,
        w: Int = width,
        h: Int = height,
        top: Float = listTop,
        bottom: Float = listBottom,
    ) = ChapterScrubGeometry.metrics(w, h, top, bottom, scroll, rowH, unit, count)

    @Test
    fun arcsMapTopToZeroAndBottomToLastIndex() {
        assertEquals(-65f, ChapterScrubGeometry.angleForIndex(0, 100), 0.001f)
        assertEquals(65f, ChapterScrubGeometry.angleForIndex(99, 100), 0.001f)
        assertEquals(0, ChapterScrubGeometry.indexForAngle(-65f, 100))
        assertEquals(99, ChapterScrubGeometry.indexForAngle(65f, 100))
        assertEquals(50, ChapterScrubGeometry.indexForAngle(0f, 100))
    }

    @Test
    fun mappingUsesDisplayCountForLargeCataloguesAndNeverLeavesIndices() {
        for (count in intArrayOf(2, 50, 200, 500, 1000)) {
            for (angle in listOf(-500f, -65f, -12.3f, 0f, 37.7f, 65f, 500f, Float.NaN)) {
                val index = ChapterScrubGeometry.indexForAngle(angle, count)
                assertTrue("count=$count angle=$angle index=$index", index in 0 until count)
            }
            assertEquals(0, ChapterScrubGeometry.indexForAngle(-65f, count))
            assertEquals(count - 1, ChapterScrubGeometry.indexForAngle(65f, count))
        }
    }

    @Test
    fun leftAndRightTracksMirrorEachOther() {
        val m = metrics()
        val radius = ChapterScrubGeometry.trackRadius(m)
        for (angle in floatArrayOf(-55f, -20f, 0f, 25f, 60f)) {
            val right = ChapterScrubGeometry.pointAt(
                m, ChapterScrubGeometry.SIDE_RIGHT, angle, radius,
            )
            val left = ChapterScrubGeometry.pointAt(
                m, ChapterScrubGeometry.SIDE_LEFT, angle, radius,
            )
            assertEquals(width.toFloat() - right.x, left.x, 0.01f)
            assertEquals(right.y, left.y, 0.01f)
            assertEquals(ChapterScrubGeometry.SIDE_RIGHT, ChapterScrubGeometry.sideAt(m, right.x, right.y))
            assertEquals(ChapterScrubGeometry.SIDE_LEFT, ChapterScrubGeometry.sideAt(m, left.x, left.y))
            assertEquals(
                ChapterScrubGeometry.indexForAngle(angle, 100),
                ChapterScrubGeometry.indexForAngle(
                    ChapterScrubGeometry.sideAngle(m, left.x, left.y), 100,
                ),
            )
        }
    }

    @Test
    fun cardInteriorIsNeverATrackStartAndBlankBandIsAccepted() {
        val m = metrics()
        val card = ChapterScrubGeometry.cardBounds(m, 1)
        val cardMiddleY = (card.top + card.bottom) / 2f
        assertEquals(1, ChapterScrubGeometry.cardAt(m, width / 2f, cardMiddleY))
        assertFalse(ChapterScrubGeometry.isTrackStart(m, width / 2f, cardMiddleY))
        assertEquals(ChapterScrubGeometry.SIDE_NONE, ChapterScrubGeometry.sideAt(m, card.right, cardMiddleY))
    }

    @Test
    fun narrowRowGapDoesNotExtendHotZoneIntoListInterior() {
        val m = metrics()
        // 两行卡片之间是空白，但列表内侧不属于侧边轨道热区。
        assertEquals(ChapterScrubGeometry.SIDE_NONE, ChapterScrubGeometry.sideAt(m, 350f, 326f))
    }

    @Test
    fun guidePointsInsideTopCardAreRejectedWhileAboveListIsUsable() {
        val m = metrics()
        val radius = ChapterScrubGeometry.trackRadius(m)
        val card = ChapterScrubGeometry.cardBounds(m, 0)
        val insideCardX = card.right - 4f
        val insideCardY = maxOf(card.top, listTop) + 4f
        assertEquals(ChapterScrubGeometry.SIDE_NONE, ChapterScrubGeometry.sideAt(m, insideCardX, insideCardY))
        val aboveList = ChapterScrubGeometry.pointAt(
            m, ChapterScrubGeometry.SIDE_RIGHT, -65f, radius,
        )
        assertEquals(ChapterScrubGeometry.SIDE_RIGHT, ChapterScrubGeometry.sideAt(m, aboveList.x, aboveList.y))
    }

    @Test
    fun scrollChangesWhichCardIsHitAndKeepsTrackGeometryUsable() {
        val atTop = metrics(scroll = 0)
        val atBottom = metrics(scroll = 700)
        assertNotEquals(
            ChapterScrubGeometry.cardBounds(atTop, 0).top,
            ChapterScrubGeometry.cardBounds(atBottom, 0).top,
        )
        val row = ChapterScrubGeometry.rowAtY(atBottom, 150f)!!
        val card = ChapterScrubGeometry.cardBounds(atBottom, row)
        assertTrue(card.top < listBottom && card.bottom > listTop)
        val cardY = (maxOf(card.top, listTop) + card.bottom) / 2f
        assertFalse(ChapterScrubGeometry.isTrackStart(atBottom, card.right - 2f, cardY))
        val radius = ChapterScrubGeometry.trackRadius(atBottom)
        val point = ChapterScrubGeometry.pointAt(atBottom, ChapterScrubGeometry.SIDE_RIGHT, 10f, radius)
        assertEquals(ChapterScrubGeometry.SIDE_RIGHT, ChapterScrubGeometry.sideAt(atBottom, point.x, point.y))
    }

    @Test
    fun listGuideRadiusStaysInsideTouchSafeCircle() {
        val m = metrics()
        val guideRadius = ChapterScrubGeometry.radius(m) -
            ChapterScrubGeometry.GUIDE_INSET_DP * m.unit
        val point = ChapterScrubGeometry.pointAt(
            m, ChapterScrubGeometry.SIDE_RIGHT, 0f, guideRadius,
        )
        assertEquals(ChapterScrubGeometry.SIDE_RIGHT, ChapterScrubGeometry.sideAt(m, point.x, point.y))
    }

    @Test
    fun invalidSizesAndSingleEntryDisableTheTrack() {
        assertEquals(ChapterScrubGeometry.SIDE_NONE, ChapterScrubGeometry.sideAt(metrics(w = 0), 0f, 0f))
        assertEquals(
            ChapterScrubGeometry.SIDE_NONE,
            ChapterScrubGeometry.sideAt(metrics(count = 1), width / 2f + 200f, height / 2f),
        )
        val tiny = metrics(w = 40, h = 40)
        assertFalse(ChapterScrubGeometry.valid(tiny))
        assertEquals(ChapterScrubGeometry.SIDE_NONE, ChapterScrubGeometry.sideAt(tiny, 39f, 20f))
    }

    @Test
    fun blankWidthFollowsScrollAndMirrorsSides() {
        val m = metrics(scroll = 0)
        val y = (listTop + listBottom) / 2f
        val left = ChapterScrubGeometry.blankWidth(m, ChapterScrubGeometry.SIDE_LEFT, y)
        val right = ChapterScrubGeometry.blankWidth(m, ChapterScrubGeometry.SIDE_RIGHT, y)
        assertTrue(left > 0f && right > 0f)
        assertTrue(abs(left - right) < 0.01f)
    }
}
