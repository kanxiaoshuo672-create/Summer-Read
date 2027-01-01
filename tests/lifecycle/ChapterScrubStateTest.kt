package com.dsh.watchreader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterScrubStateTest {
    private fun state(count: Int = 200): ChapterScrubState =
        ChapterScrubState(count, 0, ChapterScrubConfig())

    @Test
    fun beginsFromTrackAndMapsAllCatalogSizes() {
        for (count in intArrayOf(50, 200, 500, 1000)) {
            val state = ChapterScrubState(count, 0)
            assertTrue(state.beginScrub(-65f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L))
            assertEquals(0, state.previewIndex)
            assertEquals(ChapterScrubPhase.SCRUBBING, state.phase)
            // 大范围移动回到确定性的全局角度映射。
            state.move(65f, 0.9f, 2_000L)
            assertEquals(count - 1, state.previewIndex)
        }
    }

    @Test
    fun continuousSlowDragStillCoversWholeArc() {
        val state = state(1000)
        state.beginScrub(-65f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        var now = 1_000L
        var angle = -64
        while (angle <= 65) {
            now += 1_000L
            state.move(angle.toFloat(), 0.9f, now)
            angle++
        }
        assertEquals(999, state.previewIndex)

        angle = 64
        while (angle >= -65) {
            now += 1_000L
            state.move(angle.toFloat(), 0.9f, now)
            angle--
        }
        assertEquals(0, state.previewIndex)
    }

    @Test
    fun centerUsesHysteresisAndOnlyReleaseInCenterCommits() {
        val state = state(10)
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        val before = state.previewIndex
        state.move(0f, 0.50f, 1_100L)
        assertEquals(ChapterScrubPhase.SCRUBBING, state.phase)
        state.move(0f, 0.41f, 1_200L)
        assertEquals(ChapterScrubPhase.ARMED_CENTER, state.phase)
        state.move(0f, 0.46f, 1_300L)
        assertEquals(ChapterScrubPhase.ARMED_CENTER, state.phase)
        assertEquals(before, state.previewIndex)
        state.move(0f, 0.49f, 1_400L)
        assertEquals(ChapterScrubPhase.SCRUBBING, state.phase)
        state.move(0f, 0.41f, 1_500L)
        assertTrue(state.release())
        assertEquals(ChapterScrubPhase.COMMITTING, state.phase)
        assertFalse(state.release())
    }

    @Test
    fun leavingCenterDoesNotUseAngleMovedInsideCenter() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        val before = state.previewIndex
        state.move(10f, 0.40f, 1_100L)
        assertEquals(ChapterScrubPhase.ARMED_CENTER, state.phase)
        state.move(10f, 0.60f, 1_200L)
        assertEquals(ChapterScrubPhase.SCRUBBING, state.phase)
        assertEquals(before, state.previewIndex)
    }

    @Test
    fun releaseOutsideCenterStaysIdleWithoutCommitting() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_LEFT, 1_000L)
        state.release()
        assertEquals(ChapterScrubPhase.IDLE, state.phase)
        assertTrue(state.centerTap(2_000L, 100f, 100f, 16f).not())
        assertEquals(ChapterScrubPhase.IDLE, state.phase)
    }

    @Test
    fun actionCancelNeverCommitsEvenFromCenter() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.move(0f, 0.40f, 1_100L)
        assertEquals(ChapterScrubPhase.ARMED_CENTER, state.phase)
        assertTrue(state.cancel())
        assertEquals(ChapterScrubPhase.CLOSING, state.phase)
        state.release()
        assertFalse(state.centerTap(1_200L, 0f, 0f, 16f))
        state.finishClose()
        assertEquals(ChapterScrubPhase.LIST, state.phase)
    }

    @Test
    fun idleCenterDoubleTapUsesWindowAndSlop() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.release()
        assertEquals(ChapterScrubPhase.IDLE, state.phase)
        assertFalse(state.centerTap(5_000L, 100f, 100f, 16f))
        assertTrue(state.centerTap(5_300L, 110f, 105f, 16f))
        assertEquals(ChapterScrubPhase.COMMITTING, state.phase)

        val slow = state(100)
        slow.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        slow.release()
        assertFalse(slow.centerTap(6_000L, 50f, 50f, 16f))
        assertFalse(slow.centerTap(6_451L, 50f, 50f, 16f))
        assertEquals(ChapterScrubPhase.IDLE, slow.phase)
    }

    @Test
    fun idleCenterDoubleTapUsesSecondPressDownTime() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.release()
        assertFalse(state.centerTap(5_000L, 100f, 100f, 16f, 5_000L))
        assertTrue(state.centerTap(5_600L, 100f, 100f, 16f, 5_300L))
        assertEquals(ChapterScrubPhase.COMMITTING, state.phase)
    }

    @Test
    fun tapOutsideSlopStartsANewFirstTap() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.release()
        assertFalse(state.centerTap(7_000L, 100f, 100f, 16f))
        assertFalse(state.centerTap(7_050L, 140f, 100f, 16f))
        assertTrue(state.centerTap(7_100L, 145f, 100f, 16f))
    }

    @Test
    fun idleCanReenterScrubbingFromTrack() {
        val state = state(100)
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.release()
        assertEquals(ChapterScrubPhase.IDLE, state.phase)
        assertTrue(state.beginScrub(65f, ChapterScrubGeometry.SIDE_LEFT, 2_000L))
        assertEquals(ChapterScrubPhase.SCRUBBING, state.phase)
        assertEquals(99, state.previewIndex)
    }

    @Test
    fun slowMediumAndFastDragUseIncreasingLocalSensitivity() {
        val slow = state()
        slow.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        slow.move(1f, 0.9f, 2_000L)
        val slowStep = slow.previewIndex - 100

        val medium = state()
        medium.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        medium.move(1f, 0.9f, 1_100L)
        val mediumStep = medium.previewIndex - 100

        val fast = state()
        fast.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        fast.move(1f, 0.9f, 1_020L)
        val fastStep = fast.previewIndex - 100

        assertTrue("slow=$slowStep medium=$mediumStep fast=$fastStep", slowStep > 0)
        assertTrue("slow=$slowStep medium=$mediumStep", mediumStep > slowStep)
        assertTrue("medium=$mediumStep fast=$fastStep", fastStep > mediumStep)
    }

    @Test
    fun deadzoneSuppressesSmallAngleNoiseThenResponds() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        val start = state.previewIndex
        state.move(0.10f, 0.9f, 2_000L)
        assertEquals(start, state.previewIndex)
        state.move(0.60f, 0.9f, 3_000L)
        assertEquals(start + 1, state.previewIndex)
    }

    @Test
    fun crownAcceleratesWithConsecutiveEventsButIsBounded() {
        val state = state(200)
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.release()
        val start = state.previewIndex
        assertEquals(start + 1, state.onCrown(-1f, 10_000L))
        assertEquals(start + 3, state.onCrown(-1f, 10_010L))
        assertEquals(start + 6, state.onCrown(-1f, 10_020L))
        val last = state.onCrown(-20f, 10_030L)
        assertTrue(last - start <= ChapterScrubConfig().crownMaxStep * 4)
        assertEquals(-1, state.onCrown(Float.NaN, 10_040L))
        assertEquals(-1, state.onCrown(0f, 10_050L))
    }

    @Test
    fun crownDoesNotMovePreviewWhileArmedCenter() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.move(0f, 0.40f, 1_100L)
        assertEquals(ChapterScrubPhase.ARMED_CENTER, state.phase)
        assertEquals(-1, state.onCrown(-2f, 1_200L))
    }

    @Test
    fun crownFineTuneSurvivesFollowingFingerMove() {
        val state = state(200)
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        assertEquals(100, state.previewIndex)
        assertEquals(110, state.onCrown(-10f, 2_000L))
        assertEquals(120, state.onCrown(-10f, 2_600L))
        assertEquals(130, state.onCrown(-10f, 3_200L))
        assertEquals(140, state.onCrown(-10f, 3_800L))
        state.move(16f, 0.9f, 5_000L)
        assertEquals(156, state.previewIndex)
    }

    @Test
    fun crownHugeDeltaIsBoundedAndKeepsDirection() {
        val state = state(200)
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.release()
        val start = state.previewIndex
        assertEquals(
            start + ChapterScrubConfig().crownMaxStep,
            state.onCrown(-Float.MAX_VALUE, 2_000L),
        )
    }

    @Test
    fun crownDirectionReversalResetsAcceleration() {
        val state = state(200)
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        assertEquals(101, state.onCrown(-1f, 10_000L))
        assertEquals(103, state.onCrown(-1f, 10_010L))
        assertEquals(106, state.onCrown(-1f, 10_020L))
        assertEquals(105, state.onCrown(1f, 10_030L))
    }

    @Test
    fun resolvingCommitCanBeCancelled() {
        val state = state()
        state.beginScrub(0f, ChapterScrubGeometry.SIDE_RIGHT, 1_000L)
        state.release()
        assertFalse(state.centerTap(2_000L, 100f, 100f, 16f))
        assertTrue(state.centerTap(2_300L, 100f, 100f, 16f))
        assertEquals(ChapterScrubPhase.COMMITTING, state.phase)
        assertTrue(state.cancel())
        assertEquals(ChapterScrubPhase.CLOSING, state.phase)
        state.finishClose()
        assertEquals(ChapterScrubPhase.LIST, state.phase)
    }
}
