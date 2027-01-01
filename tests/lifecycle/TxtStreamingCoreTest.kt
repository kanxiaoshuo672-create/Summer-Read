package com.dsh.watchreader

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.reading.TxtBook
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import com.dsh.watchreader.reading.txt.TxtCacheConfig
import java.io.File
import java.nio.charset.Charset
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 新旧 TXT 内核的对照与流式实现回归。 */
class TxtStreamingCoreTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun matchesLegacyForChaptersBlocksPercentAndSearch() {
        val text = buildString {
            append("书名页\n作者：测试作者\n")
            repeat(1) {
                append("第一章 初见\r\n正文一\r\n\r\n")
                append("Emoji 😀 与代理对 𝄞 必须保持 UTF-16 坐标。\r\n")
                append("第二章　再会\r\n正文二\r\n")
                append("番外\r\n尾声。\r\n")
            }
        }
        val file = files.newFile("compare.txt")
        file.writeText(text, Charsets.UTF_8)
        compare(file)
    }

    @Test
    fun emptyFileAndWhitespaceTrimmingMatchLegacy() {
        val empty = files.newFile("empty-new.txt")
        compare(empty)

        val whitespace = files.newFile("whitespace.txt")
        whitespace.writeText(
            "第一章\n　　Hello  world\t\n  中文  \n\n\t \n第二章\n  lead and trail  \n",
            Charsets.UTF_8,
        )
        compare(whitespace)
    }

    @Test
    fun matchesLegacyAcrossCommonEncodings() {
        val text = "第一章 开始\n中文正文，编码测试。\n第二章 结束\n最后一行。\n"
        val cases = listOf(
            "utf8" to text.toByteArray(Charsets.UTF_8),
            "utf8-bom" to byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + text.toByteArray(Charsets.UTF_8),
            "utf16le" to byteArrayOf(0xff.toByte(), 0xfe.toByte()) + text.toByteArray(Charsets.UTF_16LE),
            "utf16be" to text.toByteArray(Charsets.UTF_16BE),
            "gb18030" to text.toByteArray(Charset.forName("GB18030")),
        )
        for ((name, bytes) in cases) {
            val file = files.newFile("$name.txt")
            file.writeBytes(bytes)
            compare(file, checkCharset = true)
        }
    }

    @Test
    fun preservesInternalWhitespaceAndIgnoresHugeTrailingWhitespaceLikeLegacy() {
        val text = "第一章\n  lead\tmid  tail  \nA" + " ".repeat(200_000) + "\nB\n\n   \n" +
            "第二章\n x\t y \n"
        val file = files.newFile("whitespace-exact.txt")
        file.writeText(text, Charsets.UTF_8)
        compare(file)
        StreamingTxtBook(file).use { book ->
            assertEquals(listOf("第一章", "lead\tmid  tail", "A", "B"), book.chapter(0).blocks.map { it.text })
            assertEquals("", book.chapter(0).error.orEmpty())
            assertEquals(listOf("x\t y"), book.chapter(1).blocks.drop(1).map { it.text })
        }
    }

    @Test
    fun normalizesCrLfCrAndLfWithoutChangingVisibleText() {
        val lf = files.newFile("lf.txt").apply { writeText("第一章\n正文一\n第二章\n正文二") }
        val crlf = files.newFile("crlf.txt").apply { writeText("第一章\r\n正文一\r\n第二章\r\n正文二") }
        val cr = files.newFile("cr.txt").apply { writeText("第一章\r正文一\r第二章\r正文二") }
        val expected = listOf(listOf("第一章", "正文一"), listOf("第二章", "正文二"))
        for (file in listOf(lf, crlf, cr)) {
            StreamingTxtBook(file).use { book ->
                assertEquals(2, book.chapterCount())
                assertEquals(expected, (0 until 2).map { index -> book.chapter(index).blocks.map { it.text } })
            }
        }
    }

    @Test
    fun keepsEmojiAndMultibyteBoundaries() {
        val text = "第一章\n😀😀😀\n第二章\n𠮷野家 𝄞\n"
        val file = files.newFile("emoji.txt")
        file.writeText(text, Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            assertEquals("😀😀😀", book.chapter(0).blocks.last().text)
            assertEquals("𠮷野家 𝄞", book.chapter(1).blocks.last().text)
            assertEquals(6, book.chapter(0).blocks.last().text!!.length)
            assertEquals(7, book.chapter(1).blocks.last().text!!.length)
        }
    }

    @Test
    fun persistsAndInvalidatesIndexOnSameSizeReplacement() {
        val file = files.newFile("replace.txt")
        file.writeText("第一章\nAAAA\n第二章\nBBBB\n", Charsets.UTF_8)
        val stamp = file.lastModified()
        StreamingTxtBook(file).use { assertEquals(listOf("第一章", "第二章"), titles(it)) }
        val indexFile = cacheFile(file, ".idx")
        assertTrue(indexFile.isFile)
        val indexModified = indexFile.lastModified()

        StreamingTxtBook(file).use { assertEquals(listOf("第一章", "第二章"), titles(it)) }
        assertEquals(indexModified, indexFile.lastModified())

        file.writeText("第三章\nCCCC\n第四章\nDDDD\n", Charsets.UTF_8)
        file.setLastModified(stamp)
        StreamingTxtBook(file).use { book ->
            assertEquals(listOf("第三章", "第四章"), titles(book))
            assertEquals("CCCC", book.chapter(0).blocks.last().text)
        }
    }

    @Test
    fun rebuildsAfterCorruptIndexAndBody() {
        val file = files.newFile("corrupt.txt")
        file.writeText("第一章\n正文\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { }
        val index = cacheFile(file, ".idx")
        index.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        StreamingTxtBook(file).use { book ->
            assertEquals("正文", book.chapter(0).blocks.last().text)
        }
        val body = cacheFile(file, ".body")
        val bytes = body.readBytes()
        bytes[0] = (bytes[0].toInt() xor 0x7f).toByte()
        body.writeBytes(bytes)
        StreamingTxtBook(file).use { book ->
            assertEquals("正文", book.chapter(0).blocks.last().text)
        }
    }

    @Test
    fun malformedUtf8MatchesLegacyReplacementBehavior() {
        val clean = "第一章\n" + "中文正文，编码测试。\n".repeat(500)
        val file = files.newFile("bad.txt")
        file.writeBytes(clean.toByteArray(Charsets.UTF_8) + byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0xfd.toByte()))
        compare(file, checkCharset = true)
    }

    @Test
    fun legacyChapterRulesAcceptedAndRejectedLinesMatch() {
        val accepted = listOf(
            "第一章", "第二章 初入江湖", "第001章", "第1章 开始", "第一卷 第一章",
            "序章", "楔子", "引子", "前言", "后记", "尾声", "番外",
            "Chapter 001", "Chapter 1 The Beginning", "　　序章",
        )
        val rejected = listOf(
            "第一章讲述了……", "第二章内容简介", "第一节课我们开始看正文",
            "第一章 这是标题吗？", "正文第一章", "第" + "一".repeat(12) + "章",
            "第一章 " + "长".repeat(41),
        )
        val file = files.newFile("rules.txt")
        file.writeText((accepted + rejected).joinToString("\n") { "$it\n正文" }, Charsets.UTF_8)
        compare(file)
    }

    @Test
    fun rejectsFilesOverTheTxtLimitBeforeBuildingCache() {
        val file = files.newFile("huge-new.txt")
        RandomAccessFile(file, "rw").use { it.setLength(Limits.TXT_BYTES + 1) }
        val error = assertThrows(java.io.IOException::class.java) { StreamingTxtBook(file) }
        assertTrue(error.message!!.contains("超过"))
    }

    @Test
    fun fallbackNeverSplitsSurrogatePairAcrossChapters() {
        val text = "a" + "😀".repeat(5000)
        val file = files.newFile("surrogate-fallback.txt")
        file.writeText(text, Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            assertTrue(book.chapterCount() > 1)
            val joined = (0 until book.chapterCount()).joinToString("") { index ->
                book.chapter(index).blocks.joinToString("") { it.text?.toString().orEmpty() }
            }
            assertEquals(text, joined)
            assertTrue(joined.none { it == '\uFFFD' })
        }
    }

    @Test
    fun longChapterCanReadArbitraryCharRangeByCheckpoints() {
        val prefix = "第一章\n"
        val body = "字".repeat(150_000)
        val file = files.newFile("long.txt")
        file.writeText(prefix + body, Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            val start = 120_000
            assertEquals(body.substring(start, start + 17_000), book.readChars(start, 17_000))
            assertEquals("第一章\n" + body.substring(0, 16), book.readChars(0, 20))
            assertEquals(
                "第一章\n" + body.substring(0, 16),
                book.readChapterChars(0, 0, 20),
            )
            assertEquals(
                body.substring(100_000, 100_200),
                book.readChapterChars(0, 4 + 100_000, 200),
            )
        }
    }

    @Test
    fun chunkReadsStayAlignedAcrossSurrogatePairsAndCheckpoints() {
        val text = "第一章\n" + "😀".repeat(70_000)
        val file = files.newFile("emoji-chunks.txt")
        file.writeText(text, Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            val start = 4 + 65_530
            val expected = text.substring(start, start + 300)
            assertEquals(expected, book.readChars(start, 300))
            assertTrue(expected.none { it == '\uFFFD' })
        }
    }

    private fun compare(file: File, checkCharset: Boolean = false) {
        val legacy = TxtBook(file)
        val streaming = StreamingTxtBook(file)
        try {
            assertEquals(legacy.title(), streaming.title())
            assertEquals(legacy.author(), streaming.author())
            assertEquals(legacy.charCount(), streaming.charCount())
            assertEquals(legacy.chapterCount(), streaming.chapterCount())
            assertEquals(legacy.volumeCount(), streaming.volumeCount())
            if (checkCharset) assertEquals(legacy.charsetName(), streaming.charsetName())
            for (index in 0 until legacy.chapterCount()) {
                val old = legacy.chapter(index)
                val fresh = streaming.chapter(index)
                assertEquals(legacy.chapterTitle(index), streaming.chapterTitle(index))
                assertEquals(legacy.isVolumeHeader(index), streaming.isVolumeHeader(index))
                assertEquals(legacy.chapterVolumeIndex(index), streaming.chapterVolumeIndex(index))
                assertEquals(old.chars, fresh.chars)
                assertEquals(old.weight, fresh.weight)
                assertEquals(old.blocks.map { it.text?.toString() }, fresh.blocks.map { it.text?.toString() })
                for (offset in listOf(0, old.chars / 3, old.chars / 2, old.chars)) {
                    assertEquals(
                        "percent chapter=$index offset=$offset",
                        legacy.percent(index, offset, old.chars),
                        streaming.percent(index, offset, fresh.chars),
                    )
                }
            }
            compareSearch(legacy, streaming, "第一章")
            compareSearch(legacy, streaming, "Emoji")
        } finally {
            legacy.close()
            streaming.close()
        }
    }

    private fun compareSearch(legacy: Book, streaming: Book, query: String) {
        fun results(book: Book) = BookSearch.search(book, query, null).map {
            listOf(it.chapter, it.offset, it.length, it.title, it.snippet)
        }
        assertEquals(results(legacy), results(streaming))
    }

    private fun titles(book: Book): List<String> = (0 until book.chapterCount()).map(book::chapterTitle)

    private fun cacheFile(source: File, suffix: String): File {
        val directory = File(source.parentFile, ".summer-read-txt")
        val file = directory.listFiles().orEmpty().firstOrNull { it.name.endsWith(suffix) }
        assertTrue("missing cache $suffix", file != null)
        return checkNotNull(file)
    }
}
