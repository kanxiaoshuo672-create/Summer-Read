package com.dsh.watchreader

import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.reading.TxtBook
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** TXT 长章分段：完整可读、标题连续、坐标兼容设置切换。 */
class TxtChapterSectionsTest {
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
}
