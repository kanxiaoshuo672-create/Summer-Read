package com.dsh.watchreader.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLayoutTest {
    @Test
    fun tabStripFitsLabelsAndClampsScroll() {
        val strip = LibraryLayout.tabStrip(
            width = 466,
            d = 1f,
            leftInset = 50f,
            labelWidths = listOf(60f, 34f, 40f, 44f, 38f, 46f),
            scroll = 0f,
        )
        assertEquals(50f, strip.left, 0.01f)
        assertEquals(416f, strip.right, 0.01f)
        assertTrue(strip.cell >= 54f)
        assertTrue(strip.maxScroll > 0f)
        assertEquals(strip.left, strip.x(0, 0f), 0.01f)
        assertEquals(strip.left + strip.cell + strip.gap, strip.x(1, 0f), 0.01f)
    }

    @Test
    fun tabStripWithNarrowScreenKeepsNonNegativeCell() {
        val strip = LibraryLayout.tabStrip(
            width = 100,
            d = 1f,
            leftInset = 60f,
            labelWidths = listOf(10f),
            scroll = 0f,
        )
        assertEquals(40f, strip.right, 0.01f)
        assertTrue(strip.cell >= 0f)
    }

    @Test
    fun actionBoundsRespectsRoundScreenInsetAndDeleteWidth() {
        val bounds = LibraryLayout.actionBounds(
            width = 466,
            d = 1f,
            rowTop = 100f,
            rowHeight = 98f,
            textAscent = -10f,
            textDescent = 3f,
            deleteLabelWidth = 40f,
            insetAt = { _, _ -> 30f },
        )
        requireNotNull(bounds)
        assertEquals(30f, bounds.pinLeft, 0.01f)
        assertEquals(231f, bounds.pinRight, 0.01f)
        assertEquals(436f, bounds.deleteRight, 0.01f)
        assertEquals(bounds.pinTop, bounds.deleteTop, 0.01f)
    }

    @Test
    fun actionBoundsInsetsTheWholeChipHeight() {
        var span: Pair<Float, Float>? = null
        val bounds = LibraryLayout.actionBounds(
            width = 466,
            d = 1f,
            rowTop = 100f,
            rowHeight = 98f,
            textAscent = -10f,
            textDescent = 3f,
            deleteLabelWidth = 40f,
            insetAt = { top, bottom ->
                span = top to bottom
                30f
            },
        )
        requireNotNull(bounds)
        assertEquals(160f, span?.first ?: 0f, 0.01f)
        assertEquals(194f, span?.second ?: 0f, 0.01f)
    }

    @Test
    fun actionBoundsReturnNullWhenTheCircleLeavesNoRoom() {
        assertNull(
            LibraryLayout.actionBounds(
                width = 466,
                d = 1f,
                rowTop = 100f,
                rowHeight = 98f,
                textAscent = -10f,
                textDescent = 3f,
                deleteLabelWidth = 200f,
                insetAt = { _, _ -> 200f },
            ),
        )
    }
}
