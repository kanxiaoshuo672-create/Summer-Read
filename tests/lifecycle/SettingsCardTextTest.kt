package com.dsh.watchreader.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCardTextTest {
    @Test
    fun everyToggleCardHasVisibleTitleAndSubtitle() {
        val types = (0..40).filter { SettingsCardSpec.isToggle(it) }
        assertTrue(types.isNotEmpty())
        for (type in types) {
            // 震动反馈的标题来自字符串资源，其余开关必须在这里有文案。
            if (type == SettingsCardSpec.T_HAPTIC) continue
            assertTrue("开关 $type 缺标题", SettingsCardText.toggleTitle(type).isNotBlank())
            assertTrue("开关 $type 缺副标题", SettingsCardText.toggleSubtitle(type, false).isNotBlank())
            assertTrue("开关 $type 缺副标题", SettingsCardText.toggleSubtitle(type, true).isNotBlank())
        }
    }

    @Test
    fun txtChapterLimitCardShowsTheConfiguredThreshold() {
        assertEquals("TXT 章节分段", SettingsCardText.txtChapterLimitTitle())
        assertEquals("每段 8000 字", SettingsCardText.txtChapterLimitSubtitle(8000))
        assertEquals("每段 1000 字", SettingsCardText.txtChapterLimitSubtitle(1000))
    }

    @Test
    fun pureReadingCardIsNoLongerBlank() {
        assertEquals("纯净阅读", SettingsCardText.toggleTitle(SettingsCardSpec.T_PURE_READING))
        assertEquals("只保留正文", SettingsCardText.toggleSubtitle(SettingsCardSpec.T_PURE_READING))
    }

    @Test
    fun shelfSortSwitchAndModeUseTheNewCopy() {
        assertEquals("书架排序方式", SettingsCardText.toggleTitle(SettingsCardSpec.T_RECENT_ON_TOP))
        assertEquals("默认顺序", SettingsCardText.toggleSubtitle(SettingsCardSpec.T_RECENT_ON_TOP, false))
        assertEquals(
            "已启用 · 按所选方式排序",
            SettingsCardText.toggleSubtitle(SettingsCardSpec.T_RECENT_ON_TOP, recentOnTop = true),
        )
        assertEquals("排序方式", SettingsCardText.shelfSortModeTitle())
        assertEquals("最近阅读优先", SettingsCardText.shelfSortModeSubtitle(0))
        assertEquals("阅读进度优先", SettingsCardText.shelfSortModeSubtitle(1))
        assertEquals("书名排序", SettingsCardText.shelfSortModeSubtitle(3))
    }

    @Test
    fun crownReverseSubtitleFollowsCurrentValue() {
        assertEquals("已关闭", SettingsCardText.toggleSubtitle(SettingsCardSpec.T_CROWN_REVERSE, false))
        assertEquals("已开启", SettingsCardText.toggleSubtitle(SettingsCardSpec.T_CROWN_REVERSE, true))
    }
}
