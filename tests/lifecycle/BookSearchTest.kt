package com.dsh.watchreader

import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.reading.TxtBook
import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索结果坐标必须与 ReaderChapterLayout 的 Block 字符坐标一致。
 *
 * 这些用例用“把一段文本任意切成多个 Block”的假书，和一份整段拼接的参考
 * 实现逐条比对 offset/length，覆盖跨段、重叠命中、短 Block、Emoji 和 200 条上限。
 */
class BookSearchTest {
    @Test
    fun findsHitsAcrossBlockBoundariesWithExactOffsets() {
        val blocks = listOf(listOf("alpha ", "beta", " gamma"), listOf("中文段落", "继续中文"))
        val book = FakeBook(listOf("第一章", "第二章"), blocks)
        val query = "alpha beta"
        assertEquals(reference(blocks, query), hits(book, query))
        assertEquals(0, search(book, query).single().offset)
    }

    @Test
    fun overlappingOccurrencesAreAllReportedInOrder() {
        val blocks = listOf(listOf("aaaa", "aa"))
        val book = FakeBook(listOf("t"), blocks)
        val query = "aa"
        val expected = listOf(0, 1, 2, 3, 4)
        assertEquals(expected, search(book, query).map { it.offset })
    }

    @Test
    fun shortBlocksStillMatchQueriesSpanningSeveralBlocks() {
        val blocks = listOf(listOf("第", "一", "章", "正", "文"))
        val book = FakeBook(listOf("t"), blocks)
        val query = "第一章"
        assertEquals(listOf(0), search(book, query).map { it.offset })
        assertEquals(3, search(book, query).single().length)
    }

    @Test
    fun chineseEnglishAndEmojiKeepUtf16Offsets() {
        val blocks = listOf(listOf("😀开头 ", "Hello 世界 ", "😀结尾"))
        val book = FakeBook(listOf("t"), blocks)
        for (query in listOf("开头", "hello", "世界", "😀结尾", "Hello 世界")) {
            val expected = reference(blocks, query)
            assertEquals("query=$query", expected, hits(book, query))
            val hit = search(book, query)
            if (hit.isNotEmpty()) {
                assertEquals("长度按 UTF-16 code unit", query.length, hit.first().length)
            }
        }
    }

    @Test
    fun caseInsensitiveMatchingIsStable() {
        val blocks = listOf(listOf("Alpha BETA", "gamma"))
        val book = FakeBook(listOf("t"), blocks)
        assertEquals(reference(blocks, "beta"), hits(book, "beta"))
        assertEquals(reference(blocks, "ALPHA"), hits(book, "ALPHA"))
    }

    @Test
    fun stopsAtTwoHundredResults() {
        val blocks = listOf(listOf("x".repeat(300)))
        val book = FakeBook(listOf("t"), blocks)
        val results = search(book, "x")
        assertEquals(BookSearch.LIMIT, results.size)
        assertEquals(199, results.last().offset)
    }

    @Test
    fun chapterTitleHitStillProducesAJumpTarget() {
        val book = FakeBook(listOf("夏天来了"), listOf(listOf("正文没有关键词")))
        val results = search(book, "夏天")
        assertEquals(1, results.size)
        assertEquals(0, results.first().offset)
        assertEquals(0, results.first().length)
        assertEquals("夏天来了", results.first().title)
    }

    @Test
    fun cancellationStopsWithoutScanningTheRest() {
        val blocks = listOf(listOf("命中 ".repeat(1000)))
        val book = FakeBook(listOf("t"), blocks)
        val results = BookSearch.search(book, "命中") { true }
        assertTrue(results.isEmpty())
    }

    @Test
    fun txtBookSearchFindsChineseInGeneratedFile() {
        val file = java.io.File.createTempFile("search", ".txt")
        try {
            file.writeText("这是用于阅读性能基线的一行正文，包含中文。\n".repeat(50))
            val book = TxtBook(file)
            try {
                val results = search(book, "性能")
                assertTrue("TXT 搜索应命中，实际 ${results.size}", results.isNotEmpty())
                assertEquals(0, results.first().chapter)
            } finally {
                book.close()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun noticeBlocksAreNotSearchableOrCounted() {
        val chapter = Chapter()
        chapter.title = "t"
        chapter.blocks.add(Block.text("正常正文"))
        chapter.blocks.add(Block.notice("章节资源缺失"))
        val book = object : Book {
            override fun title() = "t"
            override fun author() = ""
            override fun format() = "EPUB"
            override fun file() = File("t.epub")
            override fun chapterCount() = 1
            override fun chapterTitle(index: Int) = "t"
            override fun chapter(index: Int) = chapter
            override fun image(path: String?, targetWidth: Int): Bitmap? = null
            override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int) = 0
            override fun charCount() = 0L
            override fun close() = Unit
        }
        assertTrue(search(book, "正文").isNotEmpty())
        assertTrue(search(book, "资源缺失").isEmpty())
    }

    @Test
    fun longSingleBlockDoesNotLoseLateHits() {
        val body = "正".repeat(500_000) + "目标" + "文".repeat(100)
        val book = FakeBook(listOf("t"), listOf(listOf(body)))
        val results = search(book, "目标")
        assertEquals(500_000, results.single().offset)
        assertEquals(2, results.single().length)
    }

    private fun search(book: Book, query: String): List<BookSearch.Result> =
        BookSearch.search(book, query) { Thread.currentThread().isInterrupted }

    private fun hits(book: Book, query: String): List<Pair<Int, Int>> =
        search(book, query).map { it.offset to it.length }

    /** 与旧实现等价的参考：整章拼接后从 0 开始逐位置匹配。 */
    private fun reference(chapters: List<List<String>>, query: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (blocks in chapters) {
            val text = blocks.joinToString("")
            var from = 0
            while (from <= text.length - query.length) {
                val hit = text.indexOf(query, from, ignoreCase = true)
                if (hit < 0) break
                out.add(hit to query.length)
                from = hit + 1
            }
        }
        return out
    }

    private class FakeBook(
        private val titles: List<String>,
        private val chapterBlocks: List<List<String>>,
    ) : Book {
        override fun title(): String = "测试"
        override fun author(): String = ""
        override fun format(): String = "TXT"
        override fun file(): File = File("fake.txt")
        override fun chapterCount(): Int = chapterBlocks.size
        override fun chapterTitle(index: Int): String = titles[index.coerceIn(titles.indices)]
        override fun chapter(index: Int): Chapter = Chapter().apply {
            title = chapterTitle(index)
            for (value in chapterBlocks[index]) {
                blocks.add(Block.text(value))
                chars += value.length
            }
        }
        override fun image(path: String?, targetWidth: Int): Bitmap? = null
        override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int = 0
        override fun charCount(): Long = 0
        override fun close() = Unit
    }
}
