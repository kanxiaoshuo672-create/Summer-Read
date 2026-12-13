package com.dsh.watchreader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPagerTest {
    @Test
    fun pageNavigationNeverLeavesTheAvailableRange() {
        val pager = OnboardingPager(4)
        assertFalse("第一页右滑应无操作", pager.moveBy(-1))
        assertEquals(0, pager.page)

        assertTrue(pager.moveBy(1))
        assertTrue(pager.moveBy(1))
        assertTrue(pager.moveBy(1))
        assertEquals(3, pager.page)
        assertFalse("最后一页左滑应无操作", pager.moveBy(1))
        assertEquals(3, pager.page)

        repeat(40) { pager.moveBy(1) }
        assertEquals("连续快速滑动不能越界", 3, pager.page)
        assertFalse(pager.goTo(-1))
        assertFalse(pager.goTo(4))
        assertEquals(3, pager.page)
    }

    @Test
    fun eachPageRemembersItsOwnScrollOffset() {
        val pager = OnboardingPager(4)
        assertTrue(pager.setScroll(80f, 200f))
        assertEquals(80f, pager.scroll, 0f)

        assertTrue(pager.goTo(1))
        assertEquals("新页面从顶部开始", 0f, pager.scroll, 0f)
        assertTrue(pager.setScroll(30f, 200f))

        assertTrue(pager.goTo(0))
        assertEquals("返回时恢复上一页位置", 80f, pager.scroll, 0f)
        assertTrue(pager.goTo(1))
        assertEquals(30f, pager.scroll, 0f)
    }

    @Test
    fun scrollIsClampedToContentAndReloadedAfterResize() {
        val pager = OnboardingPager(4)
        assertFalse(pager.setScroll(-10f, 100f))
        assertEquals(0f, pager.scroll, 0f)
        assertTrue(pager.setScroll(140f, 100f))
        assertEquals(100f, pager.scroll, 0f)

        assertTrue(pager.clampScroll(40f))
        assertEquals("尺寸变化后不能停在不可见位置", 40f, pager.scroll, 0f)
        assertFalse(pager.clampScroll(40f))
        assertTrue(pager.goTo(1))
        assertEquals(0f, pager.scroll, 0f)
        assertTrue(pager.goTo(0))
        assertEquals(40f, pager.scroll, 0f)
    }
}
