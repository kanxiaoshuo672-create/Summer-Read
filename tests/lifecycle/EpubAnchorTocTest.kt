package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.ui.reader.TocItems
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Same-XHTML anchor entries stay display-only and map back to spine chapters. */
class EpubAnchorTocTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun navigationProducesMultipleRowsForOneSpineChapter() {
        val book = EpubBook(navFixture())
        try {
            val toc = book.tocItems()
            assertEquals(3, toc.size)
            assertEquals(listOf(0, 0, 1), toc.map { it.chapter })
            assertEquals(listOf("sec1", "sec2", null), toc.map { it.fragment })
            assertEquals(listOf("第一节", "第二节", "第二章"), toc.map { it.title })
            assertEquals("第一节", book.chapterTitle(0))
            assertEquals("第二章", book.chapterTitle(1))

            val rows = TocItems.from(book)
            assertEquals(3, rows.size)
            assertEquals(listOf(0, 0, 1), rows.map { it.chapter })
            assertEquals(listOf("sec1", "sec2", null), rows.map { it.fragment })
            assertTrue(rows.all { it.offset == 0 })
            assertNull(rows.last().fragment)
            assertEquals(0, book.anchorOffset(0, "missing-id"))
            assertEquals(0, book.anchorOffset(0, null))
        } finally {
            book.close()
        }
    }

    @Test fun booksWithoutNavigationFallBackToSpineRows() {
        val file = files.newFile("no-nav.epub")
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
                """<package><manifest>""" +
                    """<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>""" +
                    """<item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>""",
            )
            entry("a.xhtml", "<html><body><p>甲</p></body></html>")
            entry("b.xhtml", "<html><body><p>乙</p></body></html>")
        }
        val book = EpubBook(file)
        try {
            assertTrue(book.tocItems().isEmpty())
            val rows = TocItems.from(book)
            assertEquals(listOf(0, 1), rows.map { it.chapter })
            assertEquals(listOf("第 1 节", "第 2 节"), rows.map { it.title })
            assertTrue(rows.all { it.fragment == null })
        } finally {
            book.close()
        }
    }

    private fun navFixture(): File {
        val file = files.newFile("anchors.epub")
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
                """<package><manifest>""" +
                    """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""" +
                    """<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>""" +
                    """<item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>""",
            )
            entry(
                "nav.xhtml",
                """<html><body><nav epub:type="toc">""" +
                    """<a href="a.xhtml#sec1">第一节</a>""" +
                    """<a href="a.xhtml#sec2">第二节</a>""" +
                    """<a href="b.xhtml">第二章</a>""" +
                    """</nav></body></html>""",
            )
            entry("a.xhtml", "<html><body><p>甲</p></body></html>")
            entry("b.xhtml", "<html><body><p>乙</p></body></html>")
        }
        return file
    }
}
