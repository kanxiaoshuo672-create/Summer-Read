package com.dsh.watchreader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderViewStateTest {
    @Test
    fun newStateIsEmptyAndVisible() {
        val state = ReaderViewState()
        assertEquals(0f, state.scrollY(), 0.001f)
        assertEquals(0, state.maxScroll())
        assertFalse(state.layoutPending())
        assertFalse(state.layoutFailed())
        assertEquals(1f, state.fadeAlpha(), 0.001f)
    }

    @Test
    fun layoutRequestKeepsScrollButClearsOldHeightAndFailure() {
        val state = ReaderViewState()
        state.applyLayout(100, 50f)
        state.failLayout()
        state.beginLayoutRequest()
        assertEquals(50f, state.scrollY(), 0.001f)
        assertEquals(0, state.maxScroll())
        assertTrue(state.layoutPending())
        assertFalse(state.layoutFailed())
    }

    @Test
    fun applyLayoutClampsScrollToTheNewHeight() {
        val state = ReaderViewState()
        state.applyLayout(100, 150f)
        assertEquals(100f, state.scrollY(), 0.001f)
        assertEquals(100, state.maxScroll())
        state.applyLayout(100, -10f)
        assertEquals(0f, state.scrollY(), 0.001f)
        assertFalse(state.layoutPending())
        assertFalse(state.layoutFailed())
    }

    @Test
    fun failureAndCancellationDoNotInventHeight() {
        val state = ReaderViewState()
        state.beginLayoutRequest()
        state.failLayout()
        assertTrue(state.layoutFailed())
        assertFalse(state.layoutPending())
        state.beginLayoutRequest()
        state.cancelLayoutRequest()
        assertFalse(state.layoutPending())
        assertFalse(state.layoutFailed())
    }

    @Test
    fun jumpFadeFlagIsConsumedExactlyOnce() {
        val state = ReaderViewState()
        state.beginJump()
        assertEquals(0, state.maxScroll())
        assertTrue(state.consumeFadeOnLayout())
        assertFalse(state.consumeFadeOnLayout())
    }

    @Test
    fun scrollToReportsRealChangesAndClamps() {
        val state = ReaderViewState()
        state.applyLayout(80, 20f)
        assertTrue(state.scrollTo(30f))
        assertEquals(30f, state.scrollY(), 0.001f)
        assertFalse("same position is not a change", state.scrollTo(30f))
        assertTrue(state.scrollTo(200f))
        assertEquals(80f, state.scrollY(), 0.001f)
        assertTrue(state.scrollTo(-5f))
        assertEquals(0f, state.scrollY(), 0.001f)
    }
}
