package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CollectionOrderTest {
    private fun book(name: String, percent: Int = 0) = ShelfBook(
        name = name,
        pinned = false,
        progress = ReadingProgress(0, 0, percent, "", 0L),
        seconds = 0,
    )

    @Test
    fun manualCollectionFollowsBookOrderAndSkipsFinished() {
        val books = listOf(book("A"), book("B", 100), book("C"), book("D", 100))
        val collections = listOf(ReadingCollection("系列", listOf("A", "B", "C", "D")))
        assertEquals("C", CollectionOrder.nextUnread("A", books, collections, emptySet()))
        assertNull(CollectionOrder.nextUnread("C", books, collections, emptySet()))
    }

    @Test
    fun autoSeriesIsOrderedLikeTheShelf() {
        val books = listOf(book("星海 01.epub"), book("星海 02.epub"), book("星海 03.epub"))
        assertEquals("星海 02.epub", CollectionOrder.nextUnread("星海 01.epub", books, emptyList(), emptySet()))
        assertEquals("星海 03.epub", CollectionOrder.nextUnread("星海 02.epub", books, emptyList(), emptySet()))
        assertNull(CollectionOrder.nextUnread("星海 03.epub", books, emptyList(), emptySet()))
    }

    @Test
    fun nextVolumeFollowsNumberNotShelfOrder() {
        val books = listOf(book("星海 03.epub"), book("星海 01.epub"), book("星海 02.epub"))
        assertEquals("星海 02.epub", CollectionOrder.nextUnread("星海 01.epub", books, emptyList(), emptySet()))
        assertEquals("星海 03.epub", CollectionOrder.nextUnread("星海 02.epub", books, emptyList(), emptySet()))
        assertNull(CollectionOrder.nextUnread("星海 03.epub", books, emptyList(), emptySet()))
    }

    @Test
    fun lastReadableVolumeHasNoNext() {
        val books = listOf(book("A"), book("B", 100), book("C", 100))
        val collections = listOf(ReadingCollection("系列", listOf("A", "B", "C")))
        assertNull(CollectionOrder.nextUnread("A", books, collections, emptySet()))
    }

    @Test
    fun standaloneBookHasNoNext() {
        assertNull(CollectionOrder.nextUnread("A", listOf(book("A"), book("B")), emptyList(), emptySet()))
    }

    @Test
    fun singleVolumeManualCollectionHasNoNext() {
        val collections = listOf(ReadingCollection("只有一个", listOf("A")))
        assertNull(CollectionOrder.nextUnread("A", listOf(book("A")), collections, emptySet()))
    }

    @Test
    fun autoIgnoredVolumeDoesNotJoinTheSeries() {
        val books = listOf(book("星海 01.epub"), book("星海 02.epub"))
        assertNull(
            CollectionOrder.nextUnread(
                "星海 01.epub", books, emptyList(), setOf("星海 02.epub"),
            ),
        )
    }
}
