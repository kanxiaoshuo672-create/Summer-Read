package com.dsh.watchreader

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Host-JVM coverage for EPUB container/OPF/spine/navigation and ZIP resource lookup.
 * XHTML-to-block conversion and real Bitmap decoding stay device-side; the host runner
 * does not provide Android text or graphics classes.
 */
class EpubParserTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun parsesPackageMetadataSpineAndNavigation() {
        val book = EpubBook(fixture())
        try {
            assertEquals("测试书", book.title())
            assertEquals("作者甲", book.author())
            assertEquals("EPUB", book.format())
            assertEquals(1, book.chapterCount())
            assertEquals("目录文字", book.chapterTitle(0))
            assertTrue("spine XHTML must resolve inside the archive", book.chapterResourceExists(0))
            assertTrue(book.file().isFile)
        } finally {
            book.close()
        }
    }

    @Test fun closeIsIdempotentAndReadsAfterCloseFailFast() {
        val book = EpubBook(fixture())
        book.close()
        book.close()
        assertThrows(IllegalStateException::class.java) { book.chapter(0) }
        assertThrows(IllegalStateException::class.java) { book.charCount() }
    }

    @Test fun rejectsInvalidPackages() {
        val noContainer = files.newFile("invalid.epub")
        ZipOutputStream(noContainer.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write("<bad/>".toByteArray())
            zip.closeEntry()
        }
        assertThrows(Exception::class.java) { EpubBook(noContainer) }

        val missingOpf = files.newFile("bad-package.epub")
        ZipOutputStream(missingOpf.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write("<container><rootfile full-path=\"missing.opf\"/></container>".toByteArray())
            zip.closeEntry()
        }
        assertThrows(Exception::class.java) { EpubBook(missingOpf) }
    }

    @Test fun invalidZipIsRejectedWithoutLeakingABook() {
        val bad = files.newFile("bad.epub")
        bad.writeText("not a zip")
        assertThrows(Exception::class.java) { EpubBook(bad) }
    }

    @Test fun missingSpineResourceKeepsTheBookReadable() {
        val file = files.newFile("missing-chapter.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>"""
                    .toByteArray(),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("book.opf"))
            zip.write(
                ("""<package><manifest><item id="ch" href="missing.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="ch"/></spine></package>""").toByteArray(),
            )
            zip.closeEntry()
        }
        val book = EpubBook(file)
        try {
            assertEquals(1, book.chapterCount())
            assertTrue(!book.chapterResourceExists(0))
            assertTrue(book.chapter(0).blocks.isEmpty())
        } finally {
            book.close()
        }
    }

    private fun fixture(): File {
        val file = files.newFile("fixture.epub")
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to
                """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""",
            "OPS/book.opf" to
                """<package><metadata><title>测试书</title><creator>作者甲</creator></metadata>""" +
                """<manifest><item id="css" href="style.css" media-type="text/css"/>""" +
                """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""" +
                """<item id="ch" href="text/ch.xhtml" media-type="application/xhtml+xml"/></manifest>""" +
                """<spine><itemref idref="ch"/></spine></package>""",
            "OPS/nav.xhtml" to """<html><body><nav><a href="text/ch.xhtml">目录文字</a></nav></body></html>""",
            "OPS/style.css" to "p { font-weight: bold; text-indent: 2em; }",
            "OPS/text/ch.xhtml" to
                """<html><head><link rel="stylesheet" href="../style.css"/></head><body>""" +
                """<h1>标题文字</h1><p>加粗内容，继续排版！</p><img src="../images/pixel.png"/></body></html>""",
            "OPS/images/pixel.png" to "not-a-real-png",
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }
}
