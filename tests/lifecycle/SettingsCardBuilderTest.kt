package com.dsh.watchreader.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCardBuilderTest {
    @Test
    fun buildsTheSameCardOrderAndGroupBoundariesAsTheView() {
        val page = SettingsCardBuilder.build(466, 466, 1f, switchWidth = 60f, previewHeight = 80f)
        assertEquals(23, page.cards.size)
        assertEquals(
            listOf(
                SettingsCardSpec.T_THEME, SettingsCardSpec.T_TAP, SettingsCardSpec.T_CLEAN,
                SettingsCardSpec.T_PURE_READING, SettingsCardSpec.T_RECENT_ON_TOP,
                SettingsCardSpec.T_SHELF_SORT_MODE, SettingsCardSpec.T_TXT_CHAPTER_LIMIT,
                SettingsCardSpec.T_HAPTIC, SettingsCardSpec.T_HAPTIC_STRENGTH, SettingsCardSpec.T_CROWN,
                SettingsCardSpec.T_CROWN_REVERSE, SettingsCardSpec.T_TOUCH, SettingsCardSpec.T_FONT,
                SettingsCardSpec.T_SIZE, SettingsCardSpec.T_BRIGHT, SettingsCardSpec.T_LINE,
                SettingsCardSpec.T_PREVIEW, SettingsCardSpec.T_UI, SettingsCardSpec.T_MODES,
                SettingsCardSpec.T_BACKUP, SettingsCardSpec.T_GUIDE, SettingsCardSpec.T_ABOUT,
                SettingsCardSpec.T_BACK,
            ),
            page.cards.map { it.type },
        )
        assertTrue(page.cards[0].first)
        assertTrue(page.cards[12].last)
        assertTrue(page.cards[13].first)
        assertTrue(page.cards[18].last)
        assertTrue(page.cards[19].first)
        assertTrue(page.cards[21].last)
        assertTrue(page.cards[22].first)
        assertTrue(page.cards[22].last)
    }

    @Test
    fun recentOnTopIsAToggleWithTheRequestedCopy() {
        val page = SettingsCardBuilder.build(466, 466, 1f, switchWidth = 60f, previewHeight = 80f)
        val recent = page.cards.first { it.type == SettingsCardSpec.T_RECENT_ON_TOP }
        assertTrue(SettingsCardSpec.isToggle(recent.type))
        assertEquals("书架排序方式", SettingsCardText.toggleTitle(recent.type))
        assertEquals("默认顺序", SettingsCardText.toggleSubtitle(recent.type))
        assertEquals(
            "已启用 · 按所选方式排序",
            SettingsCardText.toggleSubtitle(recent.type, recentOnTop = true),
        )
    }

    @Test
    fun shelfSortModeIsAClickableRowAfterTheSwitch() {
        val page = SettingsCardBuilder.build(466, 466, 1f, switchWidth = 60f, previewHeight = 80f)
        val recentIndex = page.cards.indexOfFirst { it.type == SettingsCardSpec.T_RECENT_ON_TOP }
        val mode = page.cards.getOrNull(recentIndex + 1)
        assertNotNull(mode)
        assertEquals(SettingsCardSpec.T_SHELF_SORT_MODE, mode?.type)
        assertTrue(!SettingsCardSpec.isToggle(SettingsCardSpec.T_SHELF_SORT_MODE))
        assertTrue(!SettingsCardSpec.isStep(SettingsCardSpec.T_SHELF_SORT_MODE))
        assertEquals("排序方式", SettingsCardText.shelfSortModeTitle())
        assertEquals("最近阅读优先", SettingsCardText.shelfSortModeSubtitle(0))
        assertEquals("书名排序", SettingsCardText.shelfSortModeSubtitle(3))
    }

    @Test
    fun stepAndModeControlsGetTheirExistingGeometry() {
        val page = SettingsCardBuilder.build(466, 466, 1f, switchWidth = 60f, previewHeight = 80f)
        val size = page.cards.first { it.type == SettingsCardSpec.T_SIZE }
        assertNotNull(size.minus)
        assertNotNull(size.plus)
        assertNull(size.test)
        val chapterLimit = page.cards.first { it.type == SettingsCardSpec.T_TXT_CHAPTER_LIMIT }
        assertNotNull(chapterLimit.minus)
        assertNotNull(chapterLimit.plus)
        assertNull(chapterLimit.test)
        val haptic = page.cards.first { it.type == SettingsCardSpec.T_HAPTIC_STRENGTH }
        assertNotNull(haptic.test)
        val modes = page.cards.first { it.type == SettingsCardSpec.T_MODES }
        assertEquals(4, modes.segments.size)
        assertTrue(modes.segments.all { it.width > 0f && it.height > 0f })
    }

    @Test
    fun narrowCardsStackTheirSwitchesAndStillFitTheContent() {
        val page = SettingsCardBuilder.build(200, 300, 1f, switchWidth = 60f, previewHeight = 40f)
        val tap = page.cards.first { it.type == SettingsCardSpec.T_TAP }
        assertTrue("narrow round screen must stack the toggle", tap.stackedSwitch)
        assertTrue(page.contentH > 300f)
        assertTrue(page.prefLabelY < page.showLabelY)
        assertTrue(page.showLabelY < page.dataLabelY)
    }

    @Test
    fun aboutCardReservesRoomForTheRepositoryLine() {
        val page = SettingsCardBuilder.build(466, 466, 1f, switchWidth = 60f, previewHeight = 80f)
        val about = page.cards.first { it.type == SettingsCardSpec.T_ABOUT }
        val guide = page.cards.first { it.type == SettingsCardSpec.T_GUIDE }
        assertTrue("关于卡片要比普通行多留一行", about.bounds.height > guide.bounds.height)
    }

    @Test
    fun groupCardsKeepASmallGapAndGroupsKeepTheirWiderGaps() {
        val page = SettingsCardBuilder.build(466, 466, 1f, switchWidth = 60f, previewHeight = 80f)
        val byType = page.cards.associateBy { it.type }
        val theme = byType.getValue(SettingsCardSpec.T_THEME)
        val tap = byType.getValue(SettingsCardSpec.T_TAP)
        assertEquals(2.5f, tap.bounds.top - theme.bounds.bottom, 0.01f)

        val font = byType.getValue(SettingsCardSpec.T_FONT)
        val size = byType.getValue(SettingsCardSpec.T_SIZE)
        // 组间 18 + 下一组分组标签预留 22。
        assertEquals(40f, size.bounds.top - font.bounds.bottom, 0.01f)

        val modes = byType.getValue(SettingsCardSpec.T_MODES)
        val backup = byType.getValue(SettingsCardSpec.T_BACKUP)
        assertEquals(40f, backup.bounds.top - modes.bounds.bottom, 0.01f)

        val about = byType.getValue(SettingsCardSpec.T_ABOUT)
        val back = byType.getValue(SettingsCardSpec.T_BACK)
        assertEquals(12f, back.bounds.top - about.bounds.bottom, 0.01f)
    }

    @Test
    fun cardWidthUsesTheSameOuterPaddingAsTheBuilder() {
        val page = SettingsCardBuilder.build(466, 466, 1f, switchWidth = 60f, previewHeight = 80f)
        val width = SettingsCardBuilder.cardWidth(466, 1f)
        assertEquals(width, page.cards[0].bounds.width, 0.01f)
        assertEquals(46.6f, page.pad, 0.01f)
    }
}
