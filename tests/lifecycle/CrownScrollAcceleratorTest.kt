package com.dsh.watchreader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownScrollAcceleratorTest {
    @Test
    fun shortDetentsStayAtBaseSpeed() {
        val crown = CrownScrollAccelerator()
        assertEquals(8f, crown.stepDp(8f, 1_000L), 0.001f)
        assertEquals(8f, crown.stepDp(8f, 1_100L), 0.001f)
        // 间隔超过连续窗口后重新从基础速度开始。
        assertEquals(8f, crown.stepDp(8f, 1_500L), 0.001f)
    }

    @Test
    fun continuousRotationRampsGradually() {
        val crown = CrownScrollAccelerator()
        var now = 1_000L
        val steps = mutableListOf<Float>()
        repeat(12) {
            now += 50L
            steps += crown.stepDp(2f, now)
        }
        assertEquals(2f, steps[0], 0.001f)
        assertEquals(2f, steps[1], 0.001f)
        assertEquals(3f, steps[2], 0.001f)
        assertTrue(steps.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun continuousRotationIsCappedAtAbsoluteStep() {
        val crown = CrownScrollAccelerator(maxStepDp = 96f)
        var now = 1_000L
        var last = 0f
        repeat(40) {
            now += 30L
            last = crown.stepDp(16f, now)
        }
        assertEquals(96f, last, 0.001f)
    }

    @Test
    fun reversingDirectionResetsToBaseSpeed() {
        val crown = CrownScrollAccelerator()
        var now = 1_000L
        repeat(20) {
            now += 30L
            crown.stepDp(8f, now)
        }
        assertTrue(crown.stepDp(8f, now + 30L) > 8f)
        assertEquals(-8f, crown.stepDp(-8f, now + 60L), 0.001f)
    }

    @Test
    fun nonIncreasingEventTimesStayAtBaseSpeed() {
        val crown = CrownScrollAccelerator()
        var now = 1_000L
        repeat(20) {
            now += 30L
            crown.stepDp(8f, now)
        }
        assertEquals(8f, crown.stepDp(8f, now), 0.001f)
    }
}
