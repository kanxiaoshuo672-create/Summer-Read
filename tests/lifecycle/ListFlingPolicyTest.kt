package com.dsh.watchreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListFlingPolicyTest {
    private val policy = ListFlingPolicy(
        minVelocity = 500f,
        maxVelocity = 8_000f,
        minTravel = 16f,
    )

    @Test
    fun verticalDragWithEnoughVelocityStartsFling() {
        assertTrue(policy.shouldStart(-900f, 30f, 4f, scrollChanged = true, maxScroll = 80, blocked = false))
        assertTrue(policy.shouldStart(900f, 30f, 4f, scrollChanged = true, maxScroll = 80, blocked = false))
    }

    @Test
    fun shortTapOrHorizontalGestureDoesNotStart() {
        assertFalse(policy.shouldStart(1_000f, 8f, 2f, scrollChanged = true, maxScroll = 80, blocked = false))
        assertFalse(policy.shouldStart(1_000f, 30f, 40f, scrollChanged = true, maxScroll = 80, blocked = false))
    }

    @Test
    fun unchangedScrollOrNoRoomOrBlockedDoesNotStart() {
        assertFalse(policy.shouldStart(1_000f, 30f, 2f, scrollChanged = false, maxScroll = 80, blocked = false))
        assertFalse(policy.shouldStart(1_000f, 30f, 2f, scrollChanged = true, maxScroll = 0, blocked = false))
        assertFalse(policy.shouldStart(1_000f, 30f, 2f, scrollChanged = true, maxScroll = 80, blocked = true))
    }

    @Test
    fun tooSlowOrNonFiniteVelocityDoesNotStart() {
        assertFalse(policy.shouldStart(200f, 30f, 2f, scrollChanged = true, maxScroll = 80, blocked = false))
        assertFalse(policy.shouldStart(Float.NaN, 30f, 2f, scrollChanged = true, maxScroll = 80, blocked = false))
    }

    @Test
    fun velocityIsClamped() {
        assertEquals(8_000f, policy.clampVelocity(20_000f), 0.001f)
        assertEquals(-8_000f, policy.clampVelocity(-20_000f), 0.001f)
        assertEquals(0f, policy.clampVelocity(Float.POSITIVE_INFINITY), 0.001f)
    }
}
