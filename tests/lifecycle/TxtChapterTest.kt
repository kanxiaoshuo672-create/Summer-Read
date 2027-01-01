package com.dsh.watchreader
import java.io.File
import com.dsh.watchreader.reading.TxtBlockReader
import com.dsh.watchreader.data.Limits

import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.reading.TxtBook
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import com.dsh.watchreader.ui.reader.TocItems
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** TXT 章节索引与长章分段：完整可读、标题连续、坐标兼容设置切换。 */
class TxtChapterTest {
    @get:Rule val files = TemporaryFolder()
    private val limit = 8_000

    @Test
    fun tenThousandCharChapterSplitsIntoTwoTitledSegments() {
        val title = "第一章 开始"
        val body = "字".repeat(10_000 - title.length)
        val file = files.newFile("ten-thousand.txt")
        file.writeText("$title\n$body", Charsets.UTF_8)
        val legacy = TxtBook(file)
        val expected = visibleText(legacy, 0)
        legacy.close()

        StreamingTxtBook(file, chapterCharLimit = { limit }).use { book ->
            assertEquals(2, book.chapterCount())
            assertEquals(title, book.chapterTitle(0))
            assertEquals("$title 第二段", book.chapterTitle(1))
            val first = book.chapter(0)
            val second = book.chapter(1)
            assertEquals(limit, first.chars)
            assertEquals(2_000, second.chars)
            assertNull(first.error)
            assertNull(second.error)
            assertEquals(expected, blocks(first) + blocks(second))
            assertEquals(limit, book.visibleChars(0))
            assertEquals(2_000, book.visibleChars(1))
        }
    }

    @Test
    fun segmentBoundaryInsideALineKeepsInternalWhitespace() {
        val title = "第一章"
        val body = "A".repeat(7_996) + " ".repeat(20) + "B".repeat(1_000)
        val file = files.newFile("inline-whitespace.txt")
        file.writeText("$title\n$body", Charsets.UTF_8)
        val legacy = TxtBook(file)
        val expected = visibleText(legacy, 0)
        legacy.close()

        StreamingTxtBook(file, chapterCharLimit = { limit }).use { book ->
            assertEquals(2, book.chapterCount())
            val first = book.chapter(0)
            val second = book.chapter(1)
            assertEquals(limit, first.chars)
            assertEquals(9_019 - limit, second.chars)
            assertEquals(expected, blocks(first) + blocks(second))
            // 第二段从行内空白开始，不能把它当成行首缩进裁掉。
            assertTrue(blocks(second).startsWith(" "))
            assertTrue(blocks(first).endsWith(" "))
        }
    }

    @Test
    fun segmentBoundaryAtLineEndStartsNextLineWithoutEmptyBlock() {
        val title = "第一章"
        val file = files.newFile("line-end.txt")
        file.writeText("$title\n" + "A".repeat(7_997) + "\n" + "B".repeat(100), Charsets.UTF_8)
        val legacy = TxtBook(file)
        val expected = visibleText(legacy, 0)
        legacy.close()

        StreamingTxtBook(file, chapterCharLimit = { limit }).use { book ->
            assertEquals(2, book.chapterCount())
            val first = book.chapter(0)
            val second = book.chapter(1)
            assertEquals(limit, first.chars)
            assertEquals(100, second.chars)
            assertEquals(listOf("B".repeat(100)), second.blocks.map { it.text })
            assertEquals(expected, blocks(first) + blocks(second))
        }
    }

    @Test
    fun moreThanOneExtraSegmentUsesConsecutiveNumbers() {
        val title = "第一章"
        val body = "字".repeat(5_000 - title.length)
        val file = files.newFile("three-segments.txt")
        file.writeText("$title\n$body", Charsets.UTF_8)
        StreamingTxtBook(file, chapterCharLimit = { 2_000 }).use { book ->
            assertEquals(3, book.chapterCount())
            assertEquals(
                listOf("第一章", "第一章 第二段", "第一章 第三段"),
                (0 until 3).map(book::chapterTitle),
            )
            assertEquals(listOf(2_000, 2_000, 1_000), (0 until 3).map { book.chapter(it).chars })
        }
    }

    @Test
    fun longChapterWhitespaceAndLineTrimmingStayEquivalentToLegacy() {
        val title = "第一章 长章"
        val paragraph = "  中文 段落\t带 空白  " + "字".repeat(1_500)
        val text = buildString {
            append(title).append('\n')
            repeat(9) { append(paragraph).append('\n') }
        }
        val file = files.newFile("whitespace-long.txt")
        file.writeText(text, Charsets.UTF_8)
        val legacy = TxtBook(file)
        val expected = visibleText(legacy, 0)
        val expectedParts = (0 until legacy.chapterCount()).sumOf { legacy.chapter(it).chars }
        legacy.close()

        StreamingTxtBook(file, chapterCharLimit = { 4_000 }).use { book ->
            assertTrue(book.chapterCount() > 2)
            val joined = (0 until book.chapterCount()).joinToString("") { index -> blocks(book.chapter(index)) }
            assertEquals(expected, joined)
            assertEquals(expectedParts, (0 until book.chapterCount()).sumOf { book.chapter(it).chars })
        }
    }

    @Test
    fun splitBoundaryNeverSplitsAnEmojiSurrogatePair() {
        val title = "第一章"
        val limit = 800
        val prefix = "字".repeat(limit - title.length - 1)
        // The fixed 800-char boundary lands between the high and low surrogate
        // of this emoji. Both code units must move into the second part.
        val text = "$title\n$prefix😀尾"
        val file = files.newFile("surrogate-boundary.txt")
        file.writeText(text, Charsets.UTF_8)
        StreamingTxtBook(file, chapterCharLimit = { limit }).use { book ->
            assertEquals(2, book.chapterCount())
            val first = book.chapter(0)
            val second = book.chapter(1)
            assertEquals(limit - 1, first.chars)
            assertEquals(3, second.chars)
            assertEquals(title + prefix, blocks(first))
            assertEquals("😀尾", blocks(second))
            assertEquals(title + prefix + "😀尾", blocks(first) + blocks(second))
            assertFalse(blocks(first).last().isHighSurrogate())
            assertFalse(blocks(second).first().isLowSurrogate())
            assertEquals(799, book.toCanonicalPosition(1, 0).second)
            assertEquals(1 to 0, book.toDisplayPosition(0, 799))
            assertEquals(1 to 1, book.toDisplayPosition(0, 800))
            assertEquals(802, book.toCanonicalPosition(1, 3).second)
        }
    }

    @Test
    fun displayAndCanonicalPositionsRoundTripAcrossShiftedChapters() {
        val file = files.newFile("positions.txt")
        file.writeText("第一章\n" + "字".repeat(10_000) + "\n第二章\n正文", Charsets.UTF_8)
        StreamingTxtBook(file, chapterCharLimit = { limit }).use { book ->
            assertEquals(2, book.canonicalChapterCount())
            assertEquals(3, book.chapterCount())
            assertEquals("第一章 第二段", book.chapterTitle(1))
            assertEquals("第二章", book.chapterTitle(2))
            assertEquals(10_003, book.canonicalChapterChars(0))

            assertEquals(0 to 8_500, book.toCanonicalPosition(1, 500))
            assertEquals(1 to 2, book.toCanonicalPosition(2, 2))
            assertEquals(1 to 1_500, book.toDisplayPosition(0, 9_500))
            assertEquals(2 to 0, book.toDisplayPosition(1, 0))
            assertEquals(2 to 5, book.toDisplayPosition(1, 5))
            assertEquals(2 to 5, book.toDisplayPosition(1, 5, limit))
            // 旧版保存的物理第二章偏移 5 现在位于展示的第三个章节。
            assertEquals(1 to 5, book.toCanonicalPosition(2, 5))
        }
    }

    @Test
    fun percentIsContinuousAcrossSegmentBoundaries() {
        val file = files.newFile("percent.txt")
        file.writeText("第一章\n" + "字".repeat(9_000) + "\n第二章\n正文", Charsets.UTF_8)
        StreamingTxtBook(file, chapterCharLimit = { limit }).use { book ->
            val endOfFirst = book.percent(0, limit, 8_000)
            val startOfSecond = book.percent(1, 0, 1_003)
            val endOfChapter = book.percent(1, 1_003, 1_003)
            val nextChapter = book.percent(2, 0, 5)
            assertEquals(endOfFirst, startOfSecond)
            assertEquals(endOfChapter, nextChapter)
            assertTrue(endOfFirst < endOfChapter)
        }
    }

    @Test
    fun searchSeesTextBeyondTheOldTruncationPoint() {
        val title = "第一章"
        val file = files.newFile("search.txt")
        file.writeText("$title\n" + "甲".repeat(8_500) + "后半段线索" + "乙".repeat(100), Charsets.UTF_8)
        StreamingTxtBook(file, chapterCharLimit = { limit }).use { book ->
            val results = BookSearch.search(book, "后半段线索", null)
            assertEquals(1, results.size)
            val result = results[0]
            assertEquals(1, result.chapter)
            assertEquals(8_500 + title.length - limit, result.offset)
            assertEquals("后半段线索".length, result.length)
        }
    }

    @Test
    fun changingLimitMapsTheSameTextToTheNewSegmentLayout() {
        val file = files.newFile("limit-change.txt")
        file.writeText("第一章\n" + "字".repeat(10_000), Charsets.UTF_8)
        val limit = AtomicInteger(1_000)
        StreamingTxtBook(file, chapterCharLimit = { limit.get() }).use { book ->
            assertEquals(11, book.chapterCount())
            val oldLimit = limit.get()
            val stored = book.toCanonicalPosition(5, 20, oldLimit)
            assertEquals(0 to 5_020, stored)

            limit.set(2_000)
            assertEquals(6, book.chapterCount())
            assertEquals(2 to 1_020, book.toDisplayPosition(stored.first, stored.second, limit.get()))
            assertEquals(0 to 5_020, book.toCanonicalPosition(2, 1_020, limit.get()))
            assertNull(book.chapter(2).error)
        }
    }

    private fun blocks(chapter: Chapter): String =
        chapter.blocks.joinToString("") { it.text?.toString().orEmpty() }

    private fun visibleText(book: TxtBook, chapter: Int): String = blocks(book.chapter(chapter))


    @Test fun buildsChapterIndexFromMarkerLines() {
        val file = files.newFile("book.txt")
        file.writeText(
            "书名页\n作者：某某\n\n第一章 初见\n正文一\n\n第二章　再会\n正文二\n",
            Charsets.UTF_8,
        )
        val book = TxtBook(file)
        assertEquals(3, book.chapterCount())
        assertEquals(listOf("开始", "第一章 初见", "第二章　再会"), (0 until 3).map(book::chapterTitle))
        assertEquals(listOf("书名页", "作者：某某"), book.chapter(0).blocks.map { it.text })
        assertEquals(listOf("第一章 初见", "正文一"), book.chapter(1).blocks.map { it.text })
    }

    @Test
    fun buildsVolumeGroupsAndTocRows() {
        val file = files.newFile("volumes.txt")
        file.writeText(
            "第一卷 风起\n第一章 初见\n正文一\n第二章 再会\n正文二\n" +
                "第二卷 云涌\n第一章 新程\n正文三\n",
            Charsets.UTF_8,
        )
        for (book in listOf<Book>(TxtBook(file), StreamingTxtBook(file))) {
            try {
                assertEquals(
                    listOf("第一卷 风起", "第一章 初见", "第二章 再会", "第二卷 云涌", "第一章 新程"),
                    (0 until book.chapterCount()).map(book::chapterTitle),
                )
                assertEquals(2, book.volumeCount())
                assertEquals(
                    listOf(true, false, false, true, false),
                    (0 until book.chapterCount()).map(book::isVolumeHeader),
                )
                assertEquals(
                    listOf(0, 0, 0, 1, 1),
                    (0 until book.chapterCount()).map(book::chapterVolumeIndex),
                )
                val rows = TocItems.from(book)
                assertEquals(listOf(true, false, false, true, false), rows.map { it.isVolume })
                assertEquals(listOf(0, 0, 0, 1, 1), rows.map { it.volumeId })
                val collapsed = TocItems.visible(rows, setOf(0))
                assertEquals(
                    listOf("第一卷 风起", "第二卷 云涌", "第一章 新程"),
                    collapsed.map { it.title },
                )
                assertEquals(0, TocItems.highlightIndex(collapsed, rows, 2))
                assertEquals(
                    1,
                    TocItems.highlightIndex(TocItems.visible(rows, setOf(0, 1)), rows, 4),
                )
            } finally {
                book.close()
            }
        }
    }

    @Test
    fun volumeWithoutChildrenIsDemotedToThePreviousGroup() {
        val file = files.newFile("empty-volume.txt")
        file.writeText(
            "第一卷 风起\n第一章 开始\n正文\n第二卷 空卷\n第三卷 新篇\n第一章 新程\n正文\n",
            Charsets.UTF_8,
        )
        for (book in listOf<Book>(TxtBook(file), StreamingTxtBook(file))) {
            try {
                assertEquals(5, book.chapterCount())
                assertEquals(
                    listOf("第一卷 风起", "第一章 开始", "第二卷 空卷", "第三卷 新篇", "第一章 新程"),
                    (0 until 5).map(book::chapterTitle),
                )
                assertEquals(2, book.volumeCount())
                assertEquals(
                    listOf(true, false, false, true, false),
                    (0 until 5).map(book::isVolumeHeader),
                )
                assertEquals(listOf(0, 0, 0, 1, 1), (0 until 5).map(book::chapterVolumeIndex))
            } finally {
                book.close()
            }
        }
    }

    @Test
    fun volumeEndNotesStayInThePreviousGroup() {
        val file = files.newFile("volume-end-notes.txt")
        file.writeText(
            "第一卷 风起\n第一章 开始\n正文\n第一卷，毕\n后记\n正文\n第二卷 新篇\n第一章 新程\n正文\n",
            Charsets.UTF_8,
        )
        for (book in listOf<Book>(TxtBook(file), StreamingTxtBook(file))) {
            try {
                assertEquals(6, book.chapterCount())
                assertEquals(
                    listOf("第一卷 风起", "第一章 开始", "第一卷，毕", "后记", "第二卷 新篇", "第一章 新程"),
                    (0 until 6).map(book::chapterTitle),
                )
                assertEquals(2, book.volumeCount())
                assertEquals(
                    listOf(true, false, false, false, true, false),
                    (0 until 6).map(book::isVolumeHeader),
                )
                assertEquals(listOf(0, 0, 0, 0, 1, 1), (0 until 6).map(book::chapterVolumeIndex))
            } finally {
                book.close()
            }
        }
    }

    @Test fun skipsOverlongLinesAndKeepsFullWidthIndentTitles() {
        val long = "第" + "一".repeat(6) + "章 " + "长".repeat(40)
        val file = files.newFile("indent.txt")
        file.writeText("　　序章\n$long\n第一章 正文\n内容\n", Charsets.UTF_8)
        val book = TxtBook(file)
        // 40 字以内的全角空格标题要被识别；超长行不是章节标题。
        assertEquals(listOf("序章", "第一章 正文"), (0 until book.chapterCount()).map(book::chapterTitle))
    }

    @Test fun fallsBackToFixedSegmentsWithoutMarkers() {
        val file = files.newFile("plain.txt")
        file.writeText("正文内容\n".repeat(2000), Charsets.UTF_8)
        val book = TxtBook(file)
        assertTrue("没有章节标记时必须切成固定段", book.chapterCount() > 1)
        assertEquals("第 1 段", book.chapterTitle(0))
        assertTrue(book.chapter(0).blocks.isNotEmpty())
    }

    @Test fun capsOversizedSingleChapterInsteadOfBuildingUnboundedLayout() {
        val text = "第一章\n" + "字".repeat(Limits.MAX_CHAPTER_CHARS + 1000)
        val chapter = TxtBlockReader.read(text, 0, text.length)
        assertEquals(TxtBlockReader.TOO_LONG, chapter.error)
        assertEquals(Limits.MAX_CHAPTER_CHARS, chapter.chars)

        val manyLines = buildString {
            append("第一章\n")
            repeat(Limits.MAX_CHAPTER_BLOCKS + 50) { append("字\n") }
        }
        val lineLimited = TxtBlockReader.read(manyLines, 0, manyLines.length)
        assertEquals(TxtBlockReader.TOO_LONG, lineLimited.error)
        assertEquals(Limits.MAX_CHAPTER_BLOCKS, lineLimited.blocks.size)
    }

    @Test fun detectsUtf8AndGb18030FromSample() {
        val utf8 = "第一章 开始\n正文\n".toByteArray(Charsets.UTF_8)
        assertEquals("UTF-8", TxtBook.decode(utf8).charset)

        val gbk = "第一章 开始\n正文\n".toByteArray(charset("GB18030"))
        assertEquals("GB18030", TxtBook.decode(gbk).charset)

        val bomUtf16 = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + "第一章\n正文\n".toByteArray(Charsets.UTF_16LE)
        assertEquals("UTF-16LE", TxtBook.decode(bomUtf16).charset)
    }

    @Test fun detectsGbkWhenHeadIsAsciiOnly() {
        // 前面几十 KB 全是 ASCII、正文才是 GBK：只采样开头会被误判成 UTF-8。
        val ascii = "Chapter listing line\n".repeat(6000)
        val body = "正文内容，这是中文。\n".repeat(800)
        val data = ascii.toByteArray(Charsets.US_ASCII) + body.toByteArray(charset("GB18030"))
        assertEquals("GB18030", TxtBook.decode(data).charset)
    }

    @Test fun truncatedSampleDoesNotBreakEncodingDetection() {
        // 多字节字符正好跨过 64 KiB 采样边界时，不能误判成 GB18030。
        val prefix = "字".repeat(30_000)
        val file = files.newFile("boundary.txt")
        file.writeText(prefix, Charsets.UTF_8)
        val book = TxtBook(file)
        assertTrue(book.chapterCount() > 0)
        assertEquals("UTF-8", detectCharset(file))
    }

    private fun detectCharset(file: File): String =
        checkNotNull(TxtBook.decode(file.readBytes()).charset)

}
