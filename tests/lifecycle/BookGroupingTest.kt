package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookGroupingTest {
    private fun book(name: String, pinned: Boolean = false, percent: Int = 0) = ShelfBook(
        name = name,
        pinned = pinned,
        progress = ReadingProgress(0, 0, percent, "", 0L),
        seconds = 0,
    )

    @Test
    fun manualGroupWinsAndKeepsShelfOrder() {
        val books = listOf(book("A.epub"), book("B.epub"), book("C.epub"), book("D.epub"))
        val groups = BookGrouping.group(
            books,
            listOf(ReadingCollection("系列", listOf("C.epub", "A.epub"))),
            emptySet(),
        )
        assertEquals(listOf("c:系列", "b:B.epub", "b:D.epub"), groups.map { it.key })
        assertEquals(listOf("A.epub", "C.epub"), groups.first().books.map { it.name })
        assertTrue(groups.first().manual)
        assertFalse(groups.first().auto)
        assertTrue(groups.first().foldable)
    }

    @Test
    fun autoMergesVolumeSuffixesInVolumeOrder() {
        val groups = BookGrouping.group(
            listOf(book("星海 02.epub"), book("别的.epub"), book("星海 01.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:星海", "b:别的.epub"), groups.map { it.key })
        assertEquals("星海", groups.first().title)
        assertEquals(listOf("星海 01.epub", "星海 02.epub"), groups.first().books.map { it.name })
        assertTrue(groups.first().auto)
    }

    @Test
    fun chinesePeriodVolumesMergeAndKeepOrder() {
        val groups = BookGrouping.group(
            listOf(
                book("朔与茉莉。2.epub"),
                book("其他系列的 01.epub"),
                book("朔与茉莉。3.epub"),
                book("朔与茉莉。1.epub"),
            ),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:朔与茉莉", "b:其他系列的 01.epub"), groups.map { it.key })
        assertEquals("朔与茉莉", groups.first().title)
        assertEquals(
            listOf("朔与茉莉。1.epub", "朔与茉莉。2.epub", "朔与茉莉。3.epub"),
            groups.first().books.map { it.name },
        )
        assertTrue(groups.first().auto)
    }

    @Test
    fun chineseAndAsciiPeriodVolumesMergeTogether() {
        val groups = BookGrouping.group(
            listOf(book("朔与茉莉。1.epub"), book("朔与茉莉.2.epub"), book("朔与茉莉。3.epub")),
            emptyList(),
            emptySet(),
        )
        val group = groups.single()
        assertEquals("朔与茉莉", group.title)
        assertEquals(
            listOf("朔与茉莉。1.epub", "朔与茉莉.2.epub", "朔与茉莉。3.epub"),
            group.books.map { it.name },
        )
        assertTrue(group.auto)
    }

    @Test
    fun collectionFollowsVolumeNumberNotShelfOrder() {
        val groups = BookGrouping.group(
            listOf(book("星海.10.epub"), book("星海.2.epub"), book("星海.1.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(
            listOf("星海.1.epub", "星海.2.epub", "星海.10.epub"),
            groups.single().books.map { it.name },
        )
    }

    @Test
    fun manualCollectionAlsoFollowsVolumeNumber() {
        val groups = BookGrouping.group(
            listOf(book("A.epub"), book("星海 03.epub"), book("星海 01.epub")),
            listOf(ReadingCollection("系列", listOf("星海 03.epub", "星海 01.epub", "A.epub"))),
            emptySet(),
        )
        assertEquals(
            listOf("A.epub", "星海 01.epub", "星海 03.epub"),
            groups.first().books.map { it.name },
        )
    }

    @Test
    fun duplicateImportCopiesStaySingle() {
        val groups = BookGrouping.group(
            listOf(book("书.epub"), book("书-1.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("b:书.epub", "b:书-1.epub"), groups.map { it.key })
        assertTrue(groups.none { it.foldable })
    }

    @Test
    fun ignoredBookLeavesTheSeries() {
        val groups = BookGrouping.group(
            listOf(book("星海 01.epub"), book("星海 02.epub")),
            emptyList(),
            setOf("星海 02.epub"),
        )
        assertEquals(listOf("b:星海 01.epub", "b:星海 02.epub"), groups.map { it.key })
        assertTrue(groups.none { it.foldable })
    }

    @Test
    fun missingCollectionMembersAreSkipped() {
        val groups = BookGrouping.group(
            listOf(book("A.epub")),
            listOf(ReadingCollection("旧合集", listOf("已删除.epub"))),
            emptySet(),
        )
        assertEquals(listOf("b:A.epub"), groups.map { it.key })
    }

    @Test
    fun singleVolumeManualCollectionIsNotFoldable() {
        val groups = BookGrouping.group(
            listOf(book("A.epub")),
            listOf(ReadingCollection("只有一个", listOf("A.epub"))),
            emptySet(),
        )
        val group = groups.single()
        assertTrue(group.manual)
        assertFalse(group.foldable)
    }

    @Test
    fun autoMergesWiderVolumeNotations() {
        val groups = BookGrouping.group(
            listOf(book("星海 卷01.epub"), book("星海 卷02.epub"), book("星海 上册.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:星海"), groups.map { it.key })
        assertEquals(3, groups.single().books.size)
        assertEquals("星海", groups.single().title)
        assertTrue(groups.single().auto)
    }

    @Test
    fun volumeWordsInBracketsAndSymbolsMerge() {
        val groups = BookGrouping.group(
            listOf(book("星海（一）.epub"), book("星海 ②.epub"), book("星海 Book 3.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:星海"), groups.map { it.key })
        assertEquals(3, groups.single().books.size)
    }

    @Test
    fun tagVariantsAreNotVolumes() {
        // 只是标签不同、名字被清成一样：不算分卷，也不自动并成合集。
        val groups = BookGrouping.group(
            listOf(book("书【精校】.epub"), book("书.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("b:书【精校】.epub", "b:书.epub"), groups.map { it.key })
        assertTrue(groups.none { it.foldable })
    }

    @Test
    fun sameNameDifferentFormatsFormOneCollection() {
        // 同名不同格式：书.epub 与 书.txt 归成一个合集，而不是两行一样的书。
        val groups = BookGrouping.group(
            listOf(book("书.epub"), book("书.txt")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:书"), groups.map { it.key })
        assertEquals("书", groups.single().title)
        assertEquals(listOf("书.epub", "书.txt"), groups.single().books.map { it.name })
        assertTrue(groups.single().auto)
    }

    @Test
    fun sameNameAndVolumeFormOneCollection() {
        val groups = BookGrouping.group(
            listOf(book("书 01.epub"), book("书 01.txt"), book("书 02.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:书"), groups.map { it.key })
        assertEquals(
            listOf("书 01.epub", "书 01.txt", "书 02.epub"),
            groups.single().books.map { it.name },
        )
    }

    @Test
    fun duplicateCopyMarkerStaysSingle() {
        val groups = BookGrouping.group(
            listOf(book("书 01.epub"), book("书 01（副本）.epub"), book("书 02.epub")),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("a:书", "b:书 01（副本）.epub"), groups.map { it.key })
        assertEquals(listOf("书 01.epub", "书 02.epub"), groups.first().books.map { it.name })
    }

    @Test
    fun pinnedMemberPinsTheWholeGroup() {
        val groups = BookGrouping.group(
            listOf(book("星海 01.epub", pinned = true), book("星海 02.epub")),
            emptyList(),
            emptySet(),
        )
        assertTrue(groups.single().pinned)
    }
}
