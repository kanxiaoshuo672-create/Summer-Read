package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubBook
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** EPUB adjacent-chapter prefetch integration on the shared bounded cache. */
class EpubPreloadTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun alreadyCachedNeighborIsNotParsedAgain() {
        val book = EpubBook(fixture(4))
        try {
            book.chapter(0)
            book.chapter(1)
            val parsed = book.chapterParseCount()
            book.onReadingChapter(0)
            waitFor { book.cachedKeys().contains(1) }
            Thread.sleep(80)
            assertEquals("cached neighbor must not be parsed again", parsed, book.chapterParseCount())
        } finally {
            book.close()
        }
    }

    @Test
    fun foregroundAndPrefetchForTheSameChapterParseOnce() {
        val book = EpubBook(fixture(4))
        try {
            book.chapter(0)
            val before = book.chapterParseCount()
            book.onReadingChapter(0)
            book.chapter(1)
            waitFor { book.cachedKeys().contains(1) }
            Thread.sleep(80)
            assertEquals(before + 1, book.chapterParseCount())
        } finally {
            book.close()
        }
    }

    @Test
    fun closeWaitsForAnInFlightBookReadBeforeReleasingTheArchive() {
        val book = EpubBook(fixture(2))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val readFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val reader = Thread {
            try {
                book.charCountResumable(0, 0L) { _, _ ->
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            } catch (error: Throwable) {
                readFailure.set(error)
            }
        }.apply { start() }
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val closed = CountDownLatch(1)
        val closer = Thread {
            book.close()
            closed.countDown()
        }.apply { start() }
        Thread.sleep(80)
        assertEquals("close must wait for the active read", 1L, closed.count)
        release.countDown()
        reader.join(5_000)
        closer.join(5_000)
        assertTrue("closer finished", closed.await(1, TimeUnit.SECONDS))
        assertEquals(null, readFailure.get()?.message, readFailure.get())
    }

    @Test
    fun closeInvalidatesPendingPreloadAndRejectsLateCacheWrites() {
        val book = EpubBook(fixture(6))
        book.onReadingChapter(0)
        book.close()
        Thread.sleep(150)
        assertTrue("closed cache must remain empty", book.cachedKeys().isEmpty())
        assertThrows(IllegalStateException::class.java) { book.chapter(2) }
        assertFalse(book.cachedKeys().contains(1))
    }

    @Test
    fun repeatedOpenCloseReleasesZipDescriptors() {
        val file = fixture(2)
        EpubBook(file).close()
        val fdDir = File("/proc/self/fd")
        assumeTrue("descriptor inspection is Linux-only", fdDir.isDirectory)
        val before = fdDir.listFiles()?.size ?: 0
        repeat(40) { EpubBook(file).close() }
        val after = fdDir.listFiles()?.size ?: 0
        assertTrue("file descriptors grew from $before to $after", after <= before + 2)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(10)
    }

    private fun fixture(chapters: Int): File {
        val file = files.newFile("preload-$chapters.epub")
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
            val manifest = StringBuilder("<package><manifest>")
            val spine = StringBuilder("<spine>")
            repeat(chapters) { index ->
                manifest.append("""<item id="c$index" href="c$index.xhtml" media-type="application/xhtml+xml"/>""")
                spine.append("""<itemref idref="c$index"/>""")
                entry("c$index.xhtml", "<html><body><p>第${index}章</p></body></html>")
            }
            manifest.append("</manifest>").append(spine).append("</spine></package>")
            entry("book.opf", manifest.toString())
        }
        return file
    }
}
