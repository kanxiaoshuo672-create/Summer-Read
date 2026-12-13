package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubBook
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 同一章被多个线程同时请求时，chapterCache 只允许触发一次解析。 */
class EpubChapterConcurrencyTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun concurrentRequestsForOneChapterShareASingleParse() {
        val book = EpubBook(fixture())
        try {
            val threads = 8
            val ready = CountDownLatch(threads)
            val start = CountDownLatch(1)
            val done = CountDownLatch(threads)
            val chapters = arrayOfNulls<Chapter>(threads)
            val failures = mutableListOf<Throwable>()
            val pool = Executors.newFixedThreadPool(threads)
            repeat(threads) { index ->
                pool.execute {
                    try {
                        ready.countDown()
                        start.await(5, TimeUnit.SECONDS)
                        chapters[index] = book.chapter(0)
                    } catch (error: Throwable) {
                        synchronized(failures) { failures.add(error) }
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            pool.shutdownNow()

            assertTrue("no worker may fail: $failures", failures.isEmpty())
            val first = chapters.first()
            chapters.forEach { assertSame(first, it) }
            assertEquals("same chapter must be parsed exactly once", 1, book.chapterParseCount())
        } finally {
            book.close()
        }
    }

    private fun fixture(): File {
        val file = files.newFile("concurrent.epub")
        val body = StringBuilder("<html><body>")
        repeat(12_000) { body.append("<p>并发解析测试 $it</p>") }
        body.append("</body></html>")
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
                """<package><manifest><item id="c" href="c.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="c"/></spine></package>""",
            )
            entry("c.xhtml", body.toString())
        }
        return file
    }
}
