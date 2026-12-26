package com.dsh.watchreader.epub

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubNavigationTest {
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
}
