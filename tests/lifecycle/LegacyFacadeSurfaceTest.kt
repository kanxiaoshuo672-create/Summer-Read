package com.dsh.watchreader

import org.junit.Assert.assertTrue
import org.junit.Test

/** 旧门面可以没有调用方，但历史方法不能被无声删除。 */
class LegacyFacadeSurfaceTest {
    @Test
    fun prefsKeepsItsHistoricalCompatibilityMethods() {
        val names = Prefs::class.java.methods.mapTo(hashSetOf()) { it.name }
        assertTrue(
            "Prefs compatibility surface changed",
            names.containsAll(
                listOf(
                    "fontSize", "lineSpacing", "theme", "tapToPage", "cleanText",
                    "fontFace", "dpi", "brightness", "progress", "setPos",
                    "chapter", "offset", "percent", "lastBook", "bookmarksJson",
                    "addReading", "duration", "durationShort",
                ),
            ),
        )
    }

    @Test
    fun bookmarksKeepsItsHistoricalCompatibilityMethods() {
        val names = Bookmarks::class.java.methods.mapTo(hashSetOf()) { it.name }
        assertTrue(
            "Bookmarks compatibility surface changed",
            names.containsAll(listOf("list", "count", "hasNear", "add", "remove", "clear")),
        )
    }
}
