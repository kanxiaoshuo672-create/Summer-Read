package com.dsh.watchreader.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCardLayoutTest {
    @Test
    fun narrowCardUsesOneColumnAndStacksSwitch() {
        assertEquals(1, SettingsCardLayout.segmentColumns(150f, 1f))
        assertTrue(SettingsCardLayout.needsStackedSwitch(150f, 1f, 52f))
        assertEquals(2, SettingsCardLayout.segmentColumns(420f, 1f))
        assertTrue(!SettingsCardLayout.needsStackedSwitch(420f, 1f, 52f))
    }

    @Test
    fun stepBoundsReserveTestButtonForHapticsOnly() {
        val normal = SettingsCardLayout.stepBounds(10f, 210f, 100f, 1f, withTest = false)
        assertNull(normal.test)
        assertEquals(10f, normal.minus.left, 0.01f)
        assertEquals(210f, normal.plus.right, 0.01f)
        assertTrue(normal.minus.bottom > normal.minus.top)

        val haptic = SettingsCardLayout.stepBounds(10f, 210f, 100f, 1f, withTest = true)
        requireNotNull(haptic.test)
        assertEquals(158f, haptic.test.top, 0.01f)
        assertEquals(198f, haptic.minus.top, 0.01f)
    }

    @Test
    fun modeSegmentsFillRowsAndRespectColumns() {
        val two = SettingsCardLayout.modeSegments(10f, 210f, 100f, 1f, 4, 2)
        assertEquals(4, two.size)
        assertEquals(10f, two[0].left, 0.01f)
        assertEquals(10f, two[2].left, 0.01f)
        assertTrue(two[1].top == two[0].top)
        assertTrue(two[2].top > two[0].top)

        val one = SettingsCardLayout.modeSegments(10f, 210f, 100f, 1f, 4, 1)
        assertEquals(4, one.size)
        assertEquals(one[0].left, one[1].left, 0.01f)
        assertTrue(one[1].top > one[0].top)
    }
}
