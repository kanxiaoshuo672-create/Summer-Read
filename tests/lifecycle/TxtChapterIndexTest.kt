package com.dsh.watchreader

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.reading.TxtBlockReader
import com.dsh.watchreader.reading.TxtBook
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * TXT 打开路径的回归测试：章节索引改成按行线性扫描后，行为必须和原正则一致，
 * 编码探测改成只看样本后，常见编码仍要判断正确。
 */
class TxtChapterIndexTest {
    @get:Rule val files = TemporaryFolder()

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
