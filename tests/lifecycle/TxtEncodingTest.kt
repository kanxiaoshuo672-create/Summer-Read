package com.dsh.watchreader
import com.dsh.watchreader.reading.txt.StreamingTxtBook

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.reading.TxtBook
import com.dsh.watchreader.reading.TxtChapterRules
import java.io.RandomAccessFile
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * TXT 编码与章节识别回归。
 *
 * 这里覆盖的不只是“常见编码能不能认出来”，还包括采样漏检、坏字节比例、
 * BOM 优先级、无 BOM UTF-16 双端序，以及正文里的章节字样不能被当成标题。
 */
class TxtEncodingTest {
    @get:Rule val files = TemporaryFolder()

    private val gb18030: Charset = Charset.forName("GB18030")

    @Test
    fun emptyFileIsUtf8AndHasOneChapter() {
        val file = files.newFile("empty.txt")
        val book = TxtBook(file)
        try {
            assertEquals(1, book.chapterCount())
            assertEquals("正文", book.chapterTitle(0))
            assertEquals(0, book.chapter(0).chars)
            assertEquals(0, book.percent(0, 0, 0))
        } finally {
            book.close()
        }
    }

    @Test
    fun bomWinsOverContentHeuristics() {
        val utf8 = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            "第一章\n正文\n".toByteArray(Charsets.UTF_8)
        val decodedUtf8 = TxtBook.decode(utf8)
        assertEquals("UTF-8", decodedUtf8.charset)
        assertTrue(decodedUtf8.text!!.startsWith("第一章"))

        val le = byteArrayOf(0xff.toByte(), 0xfe.toByte()) +
            "Chapter 1\nbody\n".toByteArray(Charsets.UTF_16LE)
        assertEquals("UTF-16LE", TxtBook.decode(le).charset)

        val be = byteArrayOf(0xfe.toByte(), 0xff.toByte()) +
            "Chapter 1\nbody\n".toByteArray(Charsets.UTF_16BE)
        assertEquals("UTF-16BE", TxtBook.decode(be).charset)
    }

    @Test
    fun detectsBomlessUtf16InBothEndiannesses() {
        val text = "Chapter 1\nThe quick brown fox\nChapter 2\nbody"
        val le = text.toByteArray(Charsets.UTF_16LE)
        val be = text.toByteArray(Charsets.UTF_16BE)
        assertEquals("UTF-16LE?", TxtBook.decode(le).charset)
        assertEquals("UTF-16BE?", TxtBook.decode(be).charset)
        assertEquals(text, TxtBook.decode(le).text)
        assertEquals(text, TxtBook.decode(be).text)
    }

    @Test
    fun detectsBomlessUtf16ChineseWithNewlines() {
        val text = "第一章\n正文内容，这是中文。\n第二章\n结束。\n"
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val decoded = TxtBook.decode(text.toByteArray(charset))
            assertTrue("charset=$charset label=${decoded.charset}", decoded.charset!!.startsWith("UTF-16"))
            assertEquals(text, decoded.text)
        }
    }

    @Test
    fun oneBadByteInTheMiddleDoesNotFallBackToGb18030() {
        val clean = ("中文正文，编码测试。\n".repeat(500)).toByteArray(Charsets.UTF_8)
        val data = clean.copyOfRange(0, clean.size / 2) + byteArrayOf(0xff.toByte()) +
            clean.copyOfRange(clean.size / 2, clean.size)
        val decoded = TxtBook.decode(data)
        assertEquals("UTF-8", decoded.charset)
        assertTrue("前面和后面的中文必须保留", decoded.text!!.contains("中文正文"))
        assertTrue("坏字节数量必须可控", decoded.replacedChars in 1..4)
    }

    @Test
    fun badTailKeepsUtf8InsteadOfGarblingTheWholeBook() {
        val clean = ("这是完整的中文段落。\n".repeat(300)).toByteArray(Charsets.UTF_8)
        val data = clean + byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0xfd.toByte())
        val decoded = TxtBook.decode(data)
        assertEquals("UTF-8", decoded.charset)
        assertTrue(decoded.text!!.contains("这是完整的中文段落"))
    }

    @Test
    fun truncatedMultibyteSequenceIsStillUtf8() {
        val bytes = "中文".toByteArray(Charsets.UTF_8)
        val decoded = TxtBook.decode(bytes.copyOf(bytes.size - 1))
        assertEquals("UTF-8", decoded.charset)
        assertTrue(decoded.replacedChars >= 1)
    }

    @Test
    fun asciiHeadGb18030BodyStillSelectsGb18030() {
        val ascii = "Chapter listing line\n".repeat(6000)
        val body = "正文内容，这是中文。\n".repeat(800)
        val data = ascii.toByteArray(Charsets.US_ASCII) + body.toByteArray(gb18030)
        assertEquals("GB18030", TxtBook.decode(data).charset)
    }

    @Test
    fun mixedGarbageFallsBackToGb18030() {
        val data = byteArrayOf(0x81.toByte(), 0x40, 0xff.toByte(), 0xfe.toByte(), 0x80.toByte()) +
            "中文".toByteArray(gb18030) + byteArrayOf(0xff.toByte())
        assertEquals("GB18030", TxtBook.decode(data).charset)
    }

    @Test
    fun asciiAndChineseOnlyAndMixedContentStayRecognizable() {
        val english = "The quick brown fox jumps over the lazy dog.\n".repeat(40)
        assertEquals("UTF-8", TxtBook.decode(english.toByteArray(Charsets.UTF_8)).charset)

        val chinese = "中文字符测试，没有英文。\n".repeat(40)
        assertEquals("UTF-8", TxtBook.decode(chinese.toByteArray(Charsets.UTF_8)).charset)

        val mixed = "中文 mixed English 123，标点。\n".repeat(40)
        assertEquals("UTF-8", TxtBook.decode(mixed.toByteArray(Charsets.UTF_8)).charset)
        assertEquals(mixed, TxtBook.decode(mixed.toByteArray(Charsets.UTF_8)).text)
    }

    @Test
    fun fileLoaderUsesTheSameEncodingDecisionsAsDecode() {
        val text = "第一章\n中文正文，编码测试。\n第二章\n结束。\n"

        val gb = files.newFile("loader-gb.txt")
        gb.writeBytes(text.toByteArray(gb18030))
        val gbBook = TxtBook(gb)
        try {
            assertEquals("GB18030", gbBook.charsetName())
            assertEquals(listOf("第一章", "中文正文，编码测试。"), gbBook.chapter(0).blocks.map { it.text })
        } finally {
            gbBook.close()
        }

        val le = files.newFile("loader-utf16le.txt")
        le.writeBytes(byteArrayOf(0xff.toByte(), 0xfe.toByte()) + text.toByteArray(Charsets.UTF_16LE))
        val leBook = TxtBook(le)
        try {
            assertEquals("UTF-16LE", leBook.charsetName())
            assertEquals(
                "第一章\n中文正文，编码测试。\n",
                leBook.chapter(0).blocks.joinToString("\n") { it.text?.toString().orEmpty() } + "\n",
            )
        } finally {
            leBook.close()
        }

        val be = files.newFile("loader-utf16be.txt")
        be.writeBytes(text.toByteArray(Charsets.UTF_16BE))
        val beBook = TxtBook(be)
        try {
            assertTrue(beBook.charsetName().startsWith("UTF-16BE"))
            assertEquals(listOf("第一章", "中文正文，编码测试。"), beBook.chapter(0).blocks.map { it.text })
        } finally {
            beBook.close()
        }

        val broken = files.newFile("loader-broken.txt")
        broken.writeBytes(text.toByteArray(Charsets.UTF_8) + byteArrayOf(0xff.toByte()))
        val brokenBook = TxtBook(broken)
        try {
            assertEquals("UTF-8", brokenBook.charsetName())
            assertEquals("第一章", brokenBook.chapter(0).blocks.first().text)
        } finally {
            brokenBook.close()
        }
    }

    @Test
    fun rejectsFilesOverTheTxtLimitBeforeReadingThem() {
        val file = files.newFile("huge.txt")
        RandomAccessFile(file, "rw").use { it.setLength(Limits.TXT_BYTES + 1) }
        val error = assertThrows(java.io.IOException::class.java) { TxtBook(file) }
        assertTrue(error.message!!.contains("超过"))
    }

    @Test
    fun chapterRulesAcceptCommonNovelHeadings() {
        val accepted = listOf(
            "第一章",
            "第二章 初入江湖",
            "第001章",
            "第1章 开始",
            "第 1 章 标题",
            "第１章 标题",
            "第壹章 标题",
            "第1话 标题",
            "第1節 标题",
            "第一卷 第一章",
            "卷一 风起",
            "卷 1 标题",
            "卷之一 风起",
            "序章",
            "序言",
            "楔子",
            "引子",
            "前言",
            "后记",
            "尾声",
            "番外",
            "Chapter 001",
            "Chapter 1 The Beginning",
            "Chapter IV The Beginning",
            "Ch. 3 A New Hope",
            "Prologue",
            "Part 2 Return",
            "　　序章",
            "第一章、标题",
            "第二章 初入江湖，风云再起！",
            "第一章（一）",
            "第一章 这是标题吗？",
            "第一章 " + "长".repeat(36),
        )
        for (line in accepted) {
            assertNotNull("应识别：$line", TxtChapterRules.match(line, 0, line.length))
        }
    }

    @Test
    fun chapterRulesRejectNarrativeAndOverlongLines() {
        val rejected = listOf(
            "第一章讲述了……",
            "第二章内容简介",
            "第一节课我们开始看正文",
            "第一回合，开始了！",
            "第一节下课后才开门的。”",
            "　　第二节晚自习结束。",
            "正文第一章",
            "Chapters are not headings",
            "第" + "一".repeat(12) + "章",
            "第一章 " + "长".repeat(41),
        )
        for (line in rejected) {
            assertNull("不应识别：$line", TxtChapterRules.match(line, 0, line.length))
        }
    }

    @Test
    fun volumeHeadingsAreTaggedSeparatelyFromChapters() {
        for (line in listOf("第一卷 风起", "卷一", "卷之一 风起", "第一卷 完美世界", "第一卷 结束与开始")) {
            val heading = TxtChapterRules.matchHeading(line, 0, line.length)
            assertNotNull("应识别卷标题：$line", heading)
            assertTrue("应标记为卷标题：$line", heading!!.volume)
        }
        for (line in listOf(
            "第一章 开始", "番外", "Chapter 1",
            "第一卷，毕", "第五卷后记", "第二卷结束，明天开第三卷",
        )) {
            val heading = TxtChapterRules.matchHeading(line, 0, line.length)
            assertNotNull("应识别章节：$line", heading)
            assertFalse("不应标记为卷标题：$line", heading!!.volume)
        }
    }

    @Test
    fun chapterIndexKeepsPunctuatedTitlesButIgnoresIndentedClassPeriods() {
        val file = files.newFile("punctuated-headings.txt")
        file.writeText(
            """
            书名页
            作者：测试

            第一卷 第一章、初见？
            　　第二节晚自习结束。
            正文一。

            第 2 章 第二回，风起！
            正文二。

            第 3 章 这是标题吗？
            正文三。
            """.trimIndent(),
            Charsets.UTF_8,
        )
        val expected = listOf(
            "开始",
            "第一卷 第一章、初见？",
            "第 2 章 第二回，风起！",
            "第 3 章 这是标题吗？",
        )
        for (book in listOf<Book>(TxtBook(file), StreamingTxtBook(file))) {
            try {
                assertEquals((0 until book.chapterCount()).map(book::chapterTitle), expected)
            } finally {
                book.close()
            }
        }
    }

    @Test
    fun singleEarlyMarkerIsKeptButLateFalseMarkerFallsBack() {
        val early = files.newFile("early.txt")
        early.writeText("第一章\n正文内容\n", Charsets.UTF_8)
        val earlyBook = TxtBook(early)
        try {
            assertEquals(1, earlyBook.chapterCount())
            assertEquals("第一章", earlyBook.chapterTitle(0))
        } finally {
            earlyBook.close()
        }

        val late = files.newFile("late.txt")
        late.writeText("正文内容。\n".repeat(2000) + "第一章\n后文\n", Charsets.UTF_8)
        val lateBook = TxtBook(late)
        try {
            assertTrue(lateBook.chapterCount() > 2)
            assertEquals("第 1 段", lateBook.chapterTitle(0))
        } finally {
            lateBook.close()
        }
    }

    @Test
    fun chapterIndexIsStrictlyIncreasingWithWindowsAndUnixNewlines() {
        val file = files.newFile("newlines.txt")
        file.writeText(
            "第一章\r\n正文\r\n\r\n第二章\r\n正文\r\n" +
                "番外\r\n内容\r\n" +
                "正文里出现第一章也不应另起一章\r\n",
            Charsets.UTF_8,
        )
        val book = TxtBook(file)
        try {
            val ranges = (0 until book.chapterCount()).map { book.rawRange(it) }
            for (index in 1 until ranges.size) {
                assertTrue("章节起点必须递增", ranges[index].first > ranges[index - 1].first)
            }
            assertTrue(ranges.all { it.first >= 0 && it.last < file.readText().length })
            assertEquals(listOf("第一章", "第二章", "番外"), (0 until book.chapterCount()).map(book::chapterTitle))
        } finally {
            book.close()
        }
    }


    @Test fun decodesUtf8Gb18030Utf16AndAscii() {
        assertBook("UTF-8", "第一章\n正文 UTF-8\n".toByteArray(Charsets.UTF_8), "正文 UTF-8")
        assertBook(
            "GB18030",
            "第一章\n正文 GB18030\n".toByteArray(Charset.forName("GB18030")),
            "正文 GB18030",
        )
        val utf16 = "第一章\n正文 UTF-16\n"
        assertBook(
            "UTF-16LE",
            byteArrayOf(0xff.toByte(), 0xfe.toByte()) + utf16.toByteArray(Charsets.UTF_16LE),
            "正文 UTF-16",
        )
        assertBook("UTF-8", "Chapter 1\nbody\n".toByteArray(Charsets.US_ASCII), "body")
    }

    @Test fun damagedUtf8BytesDegradeButKeepReadableText() {
        val file = files.newFile("damaged-utf8.txt")
        val bytes = "第一章\n正文仍然可读\n".toByteArray(Charsets.UTF_8) + byteArrayOf(0xff.toByte())
        file.writeBytes(bytes)
        StreamingTxtBook(file).use { book ->
            assertEquals("UTF-8", book.charsetName())
            assertTrue(book.chapter(0).blocks.any { it.text?.toString() == "正文仍然可读" })
        }
    }

    @Test fun incompleteUtf16TailDoesNotPreventOpening() {
        val file = files.newFile("incomplete-utf16.txt")
        val bytes = byteArrayOf(0xff.toByte(), 0xfe.toByte()) +
            "第一章\n正文完整\n".toByteArray(Charsets.UTF_16LE) +
            byteArrayOf(0x41)
        file.writeBytes(bytes)
        StreamingTxtBook(file).use { book ->
            assertEquals("UTF-16LE", book.charsetName())
            val text = book.chapter(0).blocks.joinToString("") { it.text?.toString().orEmpty() }
            assertTrue(text.contains("正文完整"))
        }
    }

    private fun assertBook(charset: String, bytes: ByteArray, body: String) {
        val file = files.newFile("encoding-${charset.lowercase()}-${bytes.size}.txt")
        file.writeBytes(bytes)
        StreamingTxtBook(file).use { book ->
            assertEquals(charset, book.charsetName())
            assertEquals(body, book.chapter(0).blocks.last().text)
        }
    }

}
