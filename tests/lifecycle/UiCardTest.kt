package com.dsh.watchreader.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UiCardTest {
    @Test
    fun cardHeightKeepsStyleMinimum() {
        assertEquals(48f, UiCard.cardHeight(20f, 1f, UiCard.Style.REGULAR), 0.001f)
        assertEquals(36f, UiCard.cardHeight(20f, 1f, UiCard.Style.CHILD), 0.001f)
        assertEquals(124f, UiCard.cardHeight(20f, 1f, UiCard.Style.HERO), 0.001f)
        assertEquals(96f, UiCard.cardHeight(20f, 1f, UiCard.Style.COMPACT_HERO), 0.001f)
    }

    @Test
    fun cardHeightKeepsDesiredHeightAboveMinimum() {
        assertEquals(70f, UiCard.cardHeight(70f, 1f, UiCard.Style.REGULAR), 0.001f)
        assertEquals(140f, UiCard.cardHeight(70f, 2f, UiCard.Style.REGULAR), 0.001f)
    }

    @Test
    fun styleValuesStayWithinUnifiedContract() {
        assertEquals(48f, UiCard.Style.REGULAR.minHeight, 0f)
        assertEquals(36f, UiCard.Style.CHILD.minHeight, 0f)
        assertEquals(124f, UiCard.Style.HERO.minHeight, 0f)
        assertEquals(96f, UiCard.Style.COMPACT_HERO.minHeight, 0f)
    }

    @Test
    fun sideInsetLeavesReasonableWidthOnRoundScreen() {
        val inset = UiCard.screenSideInset(2f)
        assertEquals(26f, inset, 0.001f)
        assertEquals(414f, 466f - inset * 2f, 0.001f)
    }
}
