package com.dsh.watchreader.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingSessionClockTest {
    private var uptime = 10_000L
    private var wall = 1_700_000_000_000L

    private fun clock() = ReadingSessionClock({ uptime }, { wall })

    @Test
    fun wallClockJumpDoesNotChangeElapsedReadingTime() {
        val clock = clock()
        assertTrue(clock.start())
        uptime += 10_000
        wall += 24L * 60 * 60 * 1000

        val chunk = clock.checkpoint()

        assertEquals(10, chunk?.seconds)
        assertEquals(1_700_000_000_000L, chunk?.startWallMs)
    }

    @Test
    fun uptimeGoingBackwardsReanchorsWithoutNegativeTime() {
        val clock = clock()
        assertTrue(clock.start())
        uptime -= 5_000
        wall -= 5_000

        assertNull(clock.checkpoint())
        uptime += 3_000
        wall += 3_000
        assertEquals(3, clock.checkpoint()?.seconds)
    }

    @Test
    fun subSecondRemainderIsKeptAcrossCheckpoints() {
        val clock = clock()
        assertTrue(clock.start())
        uptime += 1_500
        wall += 1_500
        assertEquals(1, clock.checkpoint()?.seconds)

        uptime += 500
        wall += 500
        assertEquals(1, clock.checkpoint()?.seconds)
    }

    @Test
    fun stopDiscardsOnlyTheSubSecondTail() {
        val clock = clock()
        assertTrue(clock.start())
        uptime += 999
        wall += 999
        assertNull(clock.stop())
        assertTrue(!clock.isRunning())
    }
}
