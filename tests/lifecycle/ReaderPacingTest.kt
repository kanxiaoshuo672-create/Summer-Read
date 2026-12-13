package com.dsh.watchreader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动滚屏节拍：速度越慢 tick 越稀，但每 tick 至少要挪动可见的一点像素。
 */
class ReaderPacingTest {

    @Test
    fun fastScrollsAreCappedAtOneTickPerFrame() {
        assertEquals(ReaderPacing.MIN_TICK_MS, ReaderPacing.tickDelayMs(120f))
        assertEquals(ReaderPacing.MIN_TICK_MS, ReaderPacing.tickDelayMs(400f))
    }

    @Test
    fun slowScrollsSkipFramesThatWouldMoveLessThanAPixel() {
        assertEquals(40L, ReaderPacing.tickDelayMs(30f))
        assertEquals(60L, ReaderPacing.tickDelayMs(20f))
        assertEquals(ReaderPacing.MAX_TICK_MS, ReaderPacing.tickDelayMs(0f))
        assertEquals(ReaderPacing.MAX_TICK_MS, ReaderPacing.tickDelayMs(-5f))
    }

    @Test
    fun delayNeverIncreasesWithSpeed() {
        var previous = Long.MAX_VALUE
        var speed = 1f
        while (speed <= 400f) {
            val delay = ReaderPacing.tickDelayMs(speed)
            assertTrue("delay must not grow with speed at $speed", delay <= previous)
            previous = delay
            speed += 1f
        }
    }
}
