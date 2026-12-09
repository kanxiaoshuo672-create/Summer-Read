package com.dsh.watchreader.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryGeometryTest {
    @Test
    fun roundInsetExpandsAtTheTopAndBottomOfTheCircle() {
        assertEquals(2f, LibraryGeometry.roundInset(466, 466, 233f, 2f), 0.01f)
        assertEquals(233f, LibraryGeometry.roundInset(466, 466, 0f, 2f), 0.01f)
        assertEquals(0f, LibraryGeometry.roundInset(0, 466, 233f, 2f), 0.01f)
    }

    @Test
    fun contentInsetNeverDropsBelowTheMinimumTextMargin() {
        val inset = LibraryGeometry.contentInset(466, 466, 1f)
        assertTrue(inset >= 24f)
        assertTrue(inset < 233f)
    }

    @Test
    fun bandInsetReturnsTheWidestVisibleChord() {
        assertEquals(233f, LibraryGeometry.bandInset(466, 466, 83f, 450f, 200f, 150f, 1f), 0.01f)
        val top = LibraryGeometry.bandInset(466, 466, 0f, 466f, 0f, 20f, 1f)
        val middle = LibraryGeometry.bandInset(466, 466, 0f, 466f, 220f, 240f, 1f)
        assertTrue("top row must be inset more than the middle", top > middle)
    }

    @Test
    fun emptyStepAndButtonStayInsideTheListArea() {
        assertEquals(1f, LibraryGeometry.emptyStep(1f, 83f, 450f), 0.01f)
        val button = LibraryGeometry.emptyButton(466, 83f, 450f, 1f)
        assertEquals(177f, button.left, 0.01f)
        assertEquals(289f, button.right, 0.01f)
        assertEquals(155f, button.top, 0.01f)
        assertEquals(189f, button.bottom, 0.01f)
        assertTrue(button.contains(233f, 170f))
        assertFalse(button.contains(100f, 170f))
    }
}
