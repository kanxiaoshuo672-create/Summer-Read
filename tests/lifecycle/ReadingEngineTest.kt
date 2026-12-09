package com.dsh.watchreader

import com.dsh.watchreader.engine.ReadingEngine
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Test fun imageSamplingPreservesSmallImagesAndUsesViewport() {
        assertEquals(1, epubImageSampleSize(80, 100, 320, 640, 512 * 1024))
        assertEquals(4, epubImageSampleSize(1600, 2400, 320, 480, 512 * 1024))
        assertEquals(2, epubImageSampleSize(1600, 2400, 640, 960, 1024 * 1024))
    }

    @Test fun imageSamplingLimitsOversizedAndNarrowImages() {
        assertEquals(32, epubImageSampleSize(16000, 32000, 400, 800, 512 * 1024))
        assertEquals(16, epubImageSampleSize(16, 8192, 320, 640, 1024))
    }
}
