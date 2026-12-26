package com.dsh.watchreader.epub
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.ui.reader.TocItems
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.rules.TemporaryFolder

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubNavigationTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun parsesNcxTitlesAndResolvesFragments() {
        val xml = """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
              <navMap>
                <navPoint><navLabel><text>第一章</text></navLabel>
                  <content src="text/ch1.xhtml#part"/></navPoint>
                <navPoint><navLabel><text>第二章</text></navLabel>
                  <content src="text/ch2.xhtml"/></navPoint>
              </navMap>
            </ncx>
        """.trimIndent()
        val titles = EpubNavigation.parseNcx(
            ByteArrayInputStream(xml.toByteArray()),
            "OPS/toc.ncx",
        )
        assertEquals("第一章", titles["OPS/text/ch1.xhtml"])
        assertEquals("第二章", titles["OPS/text/ch2.xhtml"])
    }

    @Test
    fun truncatesOversizedChapterLabels() {
        val xml = "<ncx><navMap><navPoint><navLabel><text>${"长".repeat(1000)}</text></navLabel>" +
            "<content src=\"text/ch1.xhtml\"/></navPoint></navMap></ncx>"
        val titles = EpubNavigation.parseNcx(ByteArrayInputStream(xml.toByteArray()), "OPS/toc.ncx")
        assertEquals(200, titles.getValue("OPS/text/ch1.xhtml").length)
    }

    @Test
    fun parsesNavAnchorsAndIgnoresEmptyLabels() {
        val xml = """
            <html><body><nav>
              <a href="text/ch1.xhtml">第一章</a>
              <a href="text/ch2.xhtml">   </a>
            </nav></body></html>
        """.trimIndent()
        val titles = EpubNavigation.parseNav(
            ByteArrayInputStream(xml.toByteArray()),
            "OPS/nav.xhtml",
        )
        assertEquals("第一章", titles["OPS/text/ch1.xhtml"])
        assertTrue(titles.size == 1)
    }

    @Test
    fun keepsMultipleAnchorsAndQueriesInOneNavigationFile() {
        val xml = """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
              <navMap>
                <navPoint><navLabel><text>第一节</text></navLabel>
                  <content src="text/ch.xhtml?edition=1#sec%201"/></navPoint>
                <navPoint><navLabel><text>第二节</text></navLabel>
                  <content src="text/ch.xhtml#sec2"/></navPoint>
              </navMap>
            </ncx>
        """.trimIndent()
        val entries = EpubNavigation.parseNcxEntries(
            ByteArrayInputStream(xml.toByteArray()),
            "OPS/toc.ncx",
        )
        assertEquals(2, entries.size)
        assertEquals("OPS/text/ch.xhtml", entries[0].reference.path)
        assertEquals("edition=1", entries[0].reference.query)
        assertEquals("sec 1", entries[0].reference.fragment)
        assertEquals("sec2", entries[1].reference.fragment)
        // The legacy chapter-title map still deduplicates by archive path.
        assertEquals(
            mapOf("OPS/text/ch.xhtml" to "第一节"),
            EpubNavigation.parseNcx(ByteArrayInputStream(xml.toByteArray()), "OPS/toc.ncx"),
        )
    }

    @Test
    fun rejectsEscapingPathsThroughResolverContract() {
        val xml = """<html><body><a href="../../outside.xhtml">越界</a></body></html>"""
        val titles = EpubNavigation.parseNav(
            ByteArrayInputStream(xml.toByteArray()),
            "OPS/nav.xhtml",
        )
        assertEquals("outside.xhtml", titles.keys.single())
    }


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
