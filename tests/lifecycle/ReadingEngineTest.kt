package com.dsh.watchreader

import com.dsh.watchreader.epub.epubImageSampleSize
import com.dsh.watchreader.reading.TxtBook
import android.graphics.Bitmap
import com.dsh.watchreader.engine.ReadingEngine
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReadingEngineTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun layoutInputDoesNotMutateCachedTxtChapter() {
        val file = files.newFile("sample.txt")
        file.writeText("第一章\n你好，世界！\n第二章\n再见。")
        val book = TxtBook(file)
        val cached = book.chapter(0)
        val display = ReadingEngine.readChapter(book, 0, 320, 360)
        assertEquals(cached.chars, display.chars)
        assertEquals(cached.blocks.map { it.text }, display.blocks.map { it.text })
        assertNotSame(cached.blocks.last(), display.blocks.last())

        display.blocks.last().height = 120
        display.blocks.last().text = "changed"
        assertSame(cached, book.chapter(0))
        assertEquals(0, cached.blocks.last().height)
        assertEquals("你好，世界！", cached.blocks.last().text)
        assertNull(cached.blocks.last().layout)
    }

    @Test fun interruptedChapterReadDoesNotReturnOrCachePartialContent() {
        val file = files.newFile("interrupted.txt")
        file.writeText("第一行\n第二行")
        val book = TxtBook(file)
        Thread.currentThread().interrupt()
        try {
            assertThrows(CancellationException::class.java) {
                book.chapter(0)
            }
        } finally {
            Thread.interrupted()
        }
        assertEquals(listOf("第一行", "第二行"), ReadingEngine.readChapter(book, 0, 320, 360).blocks.map { it.text })
    }

    @Test fun failedChapterBecomesAVisibleErrorInsteadOfBlankContent() {
        val broken = object : Book {
            override fun title() = "坏书"
            override fun author() = ""
            override fun format() = "EPUB"
            override fun file() = File("broken.epub")
            override fun chapterCount() = 1
            override fun chapterTitle(index: Int) = "第一章"
            override fun chapter(index: Int): Chapter = throw IOException("boom")
            override fun image(path: String?, targetWidth: Int): Bitmap? = null
            override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int) = 0
            override fun charCount() = 0L
            override fun close() = Unit
        }
        val display = ReadingEngine.readChapter(broken, 0, 320, 360)
        assertEquals("第一章", display.title)
        assertEquals("本章内容无法解析", display.error)
        assertTrue(display.blocks.isEmpty())
    }

    @Test fun chapterErrorSurvivesTheLayoutCopy() {
        val file = files.newFile("notice.txt")
        file.writeText("第一章\n正文")
        val book = TxtBook(file)
        val source = book.chapter(0)
        source.error = "章节资源缺失"
        val display = ReadingEngine.readChapter(book, 0, 320, 360)
        assertEquals("章节资源缺失", display.error)
    }

    @Test fun prefetchChapterReadCanSkipImageDecode() {
        val chapter = Chapter().apply {
            chars = 1
            blocks.add(Block.image("cover.png"))
        }
        var imageCalls = 0
        val book = object : Book {
            override fun title() = "图片书"
            override fun author() = ""
            override fun format() = "EPUB"
            override fun file() = File("images.epub")
            override fun chapterCount() = 1
            override fun chapterTitle(index: Int) = "第一章"
            override fun chapter(index: Int): Chapter = chapter
            override fun image(path: String?, targetWidth: Int): Bitmap? {
                imageCalls++
                return null
            }
            override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int) = 0
            override fun charCount() = 0L
            override fun close() = Unit
        }

        val prefetched = ReadingEngine.readChapter(book, 0, 320, 360, loadImages = false)
        assertEquals(0, imageCalls)
        assertTrue(prefetched.blocks.filter { it.type == Block.IMAGE }.all { it.bitmap == null })

        ReadingEngine.readChapter(book, 0, 320, 360)
        assertEquals(1, imageCalls)
    }

    @Test fun imageSamplingPreservesSmallImagesAndUsesViewport() {
        assertEquals(1, epubImageSampleSize(80, 100, 320, 640, 512 * 1024))
        assertEquals(4, epubImageSampleSize(1600, 2400, 320, 480, 512 * 1024))
        assertEquals(2, epubImageSampleSize(1600, 2400, 640, 960, 1024 * 1024))
    }

    @Test fun imageSamplingLimitsOversizedAndNarrowImages() {
        assertEquals(32, epubImageSampleSize(16000, 32000, 400, 800, 512 * 1024))
        assertEquals(16, epubImageSampleSize(16, 8192, 320, 640, 1024))
    }

    @Test fun imageSamplingRejectsInvalidDimensionsAndDoesNotOverflow() {
        assertEquals(1, epubImageSampleSize(0, 100, 320, 640, 512 * 1024))
        assertEquals(1, epubImageSampleSize(100, 0, 320, 640, 512 * 1024))
        assertEquals(1, epubImageSampleSize(100, 100, 0, 640, 512 * 1024))
        assertEquals(1, epubImageSampleSize(100, 100, 320, 640, 0))
        val sample = epubImageSampleSize(Int.MAX_VALUE, Int.MAX_VALUE, 466, 466, 512 * 1024)
        assertTrue(sample >= 1)
        assertTrue("采样后像素必须落在预算内", (Int.MAX_VALUE.toLong() / sample) * (Int.MAX_VALUE.toLong() / sample) <= 512L * 1024L)
    }
}
