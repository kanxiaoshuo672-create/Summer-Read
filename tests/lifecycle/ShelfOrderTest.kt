package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfOrderTest {
    private fun book(
        name: String,
        pinned: Boolean = false,
        percent: Int = 0,
        seconds: Int = 0,
    ) = ShelfBook(
        name = name,
        pinned = pinned,
        progress = ReadingProgress(0, 0, percent, "", 0L),
        seconds = seconds,
    )

    @Test
    fun recentBookRisesBelowPinnedAndKeepsPinnedOrder() {
        val books = listOf(
            book("A.epub", pinned = true),
            book("B.epub", pinned = true),
            book("C.epub"),
            book("D.epub"),
            book("E.epub"),
        )
        val order = listOf("B.epub", "A.epub", "D.epub", "E.epub", "C.epub")

        val sorted = orderShelfBooks(books, order, recentBook = "E.epub")

        assertEquals(
            listOf("B.epub", "A.epub", "E.epub", "D.epub", "C.epub"),
            sorted.map { it.name },
        )
    }

    @Test
    fun withoutRecentBookTheShelfOrderIsUntouched() {
        val books = listOf(book("A.epub"), book("B.epub"), book("C.epub"))
        val order = listOf("C.epub", "A.epub", "B.epub")

        assertEquals(
            listOf("C.epub", "A.epub", "B.epub"),
            orderShelfBooks(books, order).map { it.name },
        )
    }

    @Test
    fun pinnedRecentBookDoesNotDisturbPinnedOrder() {
        val books = listOf(
            book("A.epub", pinned = true),
            book("B.epub", pinned = true),
            book("C.epub"),
        )
        val order = listOf("B.epub", "A.epub", "C.epub")

        val sorted = orderShelfBooks(books, order, recentBook = "A.epub")

        assertEquals(listOf("B.epub", "A.epub", "C.epub"), sorted.map { it.name })
    }

    @Test
    fun disabledSwitchFallsBackToDefaultOrderForEveryMode() {
        val books = listOf(
            book("A.epub", percent = 20, seconds = 100),
            book("B.epub", percent = 80, seconds = 50),
            book("C.epub", percent = 50, seconds = 200),
            book("D.epub", percent = 10, seconds = 300),
        )
        val order = listOf("D.epub", "B.epub", "A.epub", "C.epub")

        for (mode in ShelfSortMode.values()) {
            assertEquals(
                "mode=$mode",
                order,
                orderShelfBooks(books, order, recentBook = "C.epub", mode = null).map { it.name },
            )
        }
    }

    @Test
    fun pinnedBookStaysFirstInEveryEnabledMode() {
        val books = listOf(
            book("A.epub", percent = 20, seconds = 100),
            book("Z.epub", pinned = true, percent = 0, seconds = 0),
            book("B.epub", percent = 80, seconds = 500),
            book("C.epub", percent = 50, seconds = 50),
        )
        val order = listOf("A.epub", "B.epub", "C.epub", "Z.epub")

        for (mode in ShelfSortMode.values()) {
            val sorted = orderShelfBooks(books, order, recentBook = "B.epub", mode = mode)
            assertEquals("mode=$mode", "Z.epub", sorted.first().name)
        }
    }

    @Test
    fun recentModePutsRecentBookBehindPinnedBooks() {
        val books = listOf(
            book("A.epub", pinned = true),
            book("B.epub"),
            book("C.epub"),
            book("D.epub"),
        )
        val order = listOf("A.epub", "B.epub", "C.epub", "D.epub")

        val sorted = orderShelfBooks(books, order, recentBook = "D.epub", mode = ShelfSortMode.RECENT)

        assertEquals(listOf("A.epub", "D.epub", "B.epub", "C.epub"), sorted.map { it.name })
    }

    @Test
    fun progressModeSortsPercentDescendingThenShelfOrder() {
        val books = listOf(
            book("A.epub", percent = 20),
            book("B.epub", percent = 80),
            book("C.epub", percent = 80),
            book("D.epub", percent = 10),
        )
        val order = listOf("A.epub", "B.epub", "C.epub", "D.epub")

        val sorted = orderShelfBooks(books, order, mode = ShelfSortMode.PROGRESS)

        assertEquals(listOf("B.epub", "C.epub", "A.epub", "D.epub"), sorted.map { it.name })
    }

    @Test
    fun durationModeSortsSecondsDescendingThenShelfOrder() {
        val books = listOf(
            book("A.epub", seconds = 100),
            book("B.epub", seconds = 50),
            book("C.epub", seconds = 200),
            book("D.epub", seconds = 100),
        )
        val order = listOf("A.epub", "B.epub", "C.epub", "D.epub")

        val sorted = orderShelfBooks(books, order, mode = ShelfSortMode.DURATION)

        assertEquals(listOf("C.epub", "A.epub", "D.epub", "B.epub"), sorted.map { it.name })
    }

    @Test
    fun titleModeSortsChineseTitlesByPinyin() {
        val books = listOf(
            book("张.epub"),
            book("白.epub"),
            book("陈.epub"),
            book("阿.epub"),
        )
        val order = listOf("张.epub", "白.epub", "陈.epub", "阿.epub")

        val sorted = orderShelfBooks(books, order, mode = ShelfSortMode.TITLE)

        assertEquals(listOf("阿.epub", "白.epub", "陈.epub", "张.epub"), sorted.map { it.name })
    }

    @Test
    fun modeCyclesAndRejectsUnknownOrdinals() {
        assertEquals(ShelfSortMode.RECENT, ShelfSortMode.TITLE.next())
        assertEquals(ShelfSortMode.PROGRESS, ShelfSortMode.RECENT.next())
        assertEquals(ShelfSortMode.RECENT, ShelfSortMode.fromOrdinal(99))
        assertEquals(ShelfSortMode.DURATION, ShelfSortMode.fromOrdinal(2))
    }
}
