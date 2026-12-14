package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.Block
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderGestureHandlerTest {
    @Test
    fun pillActionDependsOnTheStateWhenTheFingerWentDown() {
        assertEquals(ReaderGestureHandler.PillAction.NONE,
            ReaderGestureHandler.pill(false, false, false))
        assertEquals(ReaderGestureHandler.PillAction.START_AUTO,
            ReaderGestureHandler.pill(false, true, false))
        assertEquals(ReaderGestureHandler.PillAction.STOP_AUTO,
            ReaderGestureHandler.pill(true, false, true))
    }

    @Test
    fun failedLayoutRetriesBeforeAnyTapNavigation() {
        assertEquals(ReaderGestureHandler.TapAction.RETRY,
            ReaderGestureHandler.tap(true, false, ReaderGestureHandler.NavTarget.PREV, false, false, true))
    }

    @Test
    fun chapterNavigationWinsOverTapToPageSetting() {
        assertEquals(ReaderGestureHandler.TapAction.PREV_CHAPTER,
            ReaderGestureHandler.tap(false, true, ReaderGestureHandler.NavTarget.PREV, false, false, false))
        assertEquals(ReaderGestureHandler.TapAction.NEXT_CHAPTER,
            ReaderGestureHandler.tap(false, true, ReaderGestureHandler.NavTarget.NEXT, false, false, true))
    }

    @Test
    fun tapToPageAndBlockedCardsAreRespected() {
        assertEquals(ReaderGestureHandler.TapAction.IGNORE,
            ReaderGestureHandler.tap(false, true, ReaderGestureHandler.NavTarget.NONE, false, false, true))
        assertEquals(ReaderGestureHandler.TapAction.IGNORE,
            ReaderGestureHandler.tap(false, true, ReaderGestureHandler.NavTarget.NONE, true, true, true))
        assertEquals(ReaderGestureHandler.TapAction.PAGE_FORWARD,
            ReaderGestureHandler.tap(false, true, ReaderGestureHandler.NavTarget.NONE, true, false, true))
        assertEquals(ReaderGestureHandler.TapAction.PAGE_BACK,
            ReaderGestureHandler.tap(false, true, ReaderGestureHandler.NavTarget.NONE, true, false, false))
    }

    @Test
    fun layoutNotReadyIgnoresTheTap() {
        assertEquals(ReaderGestureHandler.TapAction.IGNORE,
            ReaderGestureHandler.tap(false, false, ReaderGestureHandler.NavTarget.NONE, true, false, true))
    }

    @Test
    fun onlyNavigationCardsBlockPageTapButEndMarkerDoesNot() {
        assertTrue(ReaderGestureHandler.blocksPageTap(Block.NAV_PREV))
        assertTrue(ReaderGestureHandler.blocksPageTap(Block.NAV_NEXT))
        assertFalse("全书完区域必须还能触发末页翻页/合集续读", ReaderGestureHandler.blocksPageTap(Block.END))
        assertFalse(ReaderGestureHandler.blocksPageTap(Block.TEXT))
    }

    @Test
    fun overscrollMapsToPreviousOrNextChapter() {
        assertEquals(ReaderGestureHandler.OverscrollAction.PREV_CHAPTER,
            ReaderGestureHandler.overscroll(-40f))
        assertEquals(ReaderGestureHandler.OverscrollAction.NEXT_CHAPTER,
            ReaderGestureHandler.overscroll(40f))
        assertEquals(ReaderGestureHandler.OverscrollAction.NEXT_CHAPTER,
            ReaderGestureHandler.overscroll(0f))
    }
}
