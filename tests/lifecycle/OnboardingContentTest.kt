package com.dsh.watchreader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingContentTest {
    @Test
    fun hasFourAiryPagesWithTwoCardsEach() {
        assertEquals(4, OnboardingContent.pages.size)
        assertEquals(listOf(2, 2, 2, 2), OnboardingContent.pages.map { it.cards.size })
        assertEquals(2, OnboardingContent.maxCards)
    }

    @Test
    fun everyGuideStringIsPresentAndEachVisibleLabelIsUnique() {
        val page = OnboardingContent.pages
        val labels = page.map { it.titleRes } +
            page.map { it.subtitleRes } +
            page.flatMap { item -> item.cards.map { it.titleRes } }
        val notes = page.map { it.noteRes }
        val bodies = page.flatMap { item -> item.cards.map { it.bodyRes } }

        assertTrue("引导文案不能引用空资源", (labels + notes + bodies).all { it != 0 })
        assertEquals("页面标题和卡片标题不应重复", labels.size, labels.distinct().size)
        assertNotEquals(page[0].titleRes, page[1].titleRes)
        assertNotEquals(page[1].titleRes, page[2].titleRes)
        assertNotEquals(page[2].titleRes, page[3].titleRes)
        assertEquals("每页都应有补充说明", 4, notes.distinct().size)
        assertEquals("每张卡片应有独立说明", bodies.size, bodies.distinct().size)
    }
}
