package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.reading.TxtBook
import com.dsh.watchreader.engine.PositionMapper
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 阅读进度坐标回归：章内偏移是 UTF-16 code unit 的可见文本坐标，章节起止是
 * 原文坐标；两者必须经过 PositionMapper 折算，不能直接相加。
 */
class ReaderPositionTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun mapperUsesUtf16UnitsAndClampsSafely() {
        assertEquals(3, "😀a".length)
        assertEquals(2.0 / 3.0, PositionMapper.ratio(2, 3), 1e-9)
        assertEquals(0.0, PositionMapper.ratio(-4, 3), 0.0)
        assertEquals(1.0, PositionMapper.ratio(99, 3), 0.0)
        assertEquals(0.0, PositionMapper.ratio(5, 0), 0.0)
        assertEquals(0, PositionMapper.percent(0, 0, 0.5, 100))
        assertEquals(100, PositionMapper.percent(99, 50, 1.0, 100))
        // 权重与 total 都按 Long 计算，10GB 级也不会在乘 100 时溢出。
        assertEquals(50, PositionMapper.percent(4_000_000_000L, 1_000_000_000L, 1.0, 10_000_000_000L))
        assertEquals(100, PositionMapper.percentOf(20_000_000_000L, 10_000_000_000L))
    }

    @Test
    fun txtVisibleCountsMatchLoadedChapterAndProgressIsMonotonic() {
        val file = files.newFile("progress.txt")
        file.writeText(
            "书名页\n作者：某人\n\n" +
                "第一章 初见\n\n　　第一段。\n第二段。\n\n" +
                "第二章　再会\n只有一行\n\n" +
                "第三章 结束\n最后一段。\n",
            Charsets.UTF_8,
        )
        val book = TxtBook(file)
        try {
            assertTrue(book.chapterCount() >= 4)
            var previous = -1
            for (chapter in 0 until book.chapterCount()) {
                val visible = book.visibleChars(chapter)
                assertEquals(
                    "章内可见字数必须与 chapter() 实际生成的 Block 总长一致",
                    visible,
                    book.chapter(chapter).chars,
                )
                for (offset in 0..visible) {
                    val percent = book.percent(chapter, offset, visible)
                    assertTrue(
                        "chapter=$chapter offset=$offset previous=$previous percent=$percent",
                        percent in 0..100 && percent >= previous,
                    )
                    previous = percent
                }
                assertEquals(
                    "章尾必须正好落在下一章起点",
                    book.percent(chapter, visible, visible),
                    if (chapter + 1 < book.chapterCount()) book.percent(chapter + 1, 0, book.visibleChars(chapter + 1))
                    else 100,
                )
            }
            assertEquals(0, book.percent(0, 0, book.visibleChars(0)))
        } finally {
            book.close()
        }
    }

    @Test
    fun txtPercentIsStableBeforeAnyChapterIsLoaded() {
        val file = files.newFile("stable.txt")
        file.writeText("第一章\n" + "正文。".repeat(500) + "\n第二章\n" + "后文。".repeat(500))
        val book = TxtBook(file)
        try {
            val withoutLoad = book.percent(1, 200, book.visibleChars(1))
            book.chapter(1)
            assertEquals(withoutLoad, book.percent(1, 200, book.visibleChars(1)))
        } finally {
            book.close()
        }
    }

    @Test
    fun surrogatePairsKeepProgressInsideChapter() {
        val file = files.newFile("emoji.txt")
        file.writeText("第一章\n😀😀正文😀\n第二章\n结束")
        val book = TxtBook(file)
        try {
            val chars = book.visibleChars(0)
            val text = book.chapter(0).blocks.joinToString("") { it.text?.toString().orEmpty() }
            assertEquals(text.length, chars)
            // 偏移 2 正好落在 2 个代理对的末尾，不应被当成半个字符。
            val atTwo = book.percent(0, 2, chars)
            val atThree = book.percent(0, 3, chars)
            assertTrue(atTwo <= atThree)
            assertTrue(atThree <= book.percent(0, chars, chars))
        } finally {
            book.close()
        }
    }

    @Test
    fun emptyChapterDoesNotJumpToItsEnd() {
        val file = files.newFile("empty.txt")
        file.writeText("第一章\n\n\n第二章\n正文\n")
        val book = TxtBook(file)
        try {
            val empty = (0 until book.chapterCount()).firstOrNull { book.visibleChars(it) == 0 }
            if (empty != null) {
                val start = book.percent(empty, 0, 0)
                assertEquals(start, book.percent(empty, 0, 5))
                if (empty + 1 < book.chapterCount()) {
                    assertTrue(start <= book.percent(empty + 1, 0, book.visibleChars(empty + 1)))
                }
            }
        } finally {
            book.close()
        }
    }

    @Test
    fun epubPercentUsesSharedMapperAndIsMonotonic() {
        val file = files.newFile("progress.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry(
                "META-INF/container.xml",
                """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
            )
            entry(
                "book.opf",
                """<package><metadata><title>进度</title></metadata><manifest>""" +
                    """<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>""" +
                    """<item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>""",
            )
            entry("a.xhtml", "<html><body><p>第一章正文</p></body></html>")
            entry("b.xhtml", "<html><body><p>第二章正文</p></body></html>")
        }
        val book = EpubBook(file)
        try {
            var previous = -1
            for (chapter in 0 until book.chapterCount()) {
                val chars = book.chapter(chapter).chars
                for (offset in 0..chars) {
                    val percent = book.percent(chapter, offset, chars)
                    assertTrue("chapter=$chapter offset=$offset percent=$percent", percent in 0..100 && percent >= previous)
                    previous = percent
                }
                if (chapter == 0) assertEquals(0, book.percent(chapter, 0, 0))
            }
            assertEquals(100, book.percent(book.chapterCount() - 1, 1, 1))
        } finally {
            book.close()
        }
    }

    private fun zipEntry(zip: ZipOutputStream, name: String, value: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(value.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}
