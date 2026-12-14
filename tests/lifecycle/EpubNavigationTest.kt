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
    fun rejectsEscapingPathsThroughResolverContract() {
        val xml = """<html><body><a href="../../outside.xhtml">越界</a></body></html>"""
        val titles = EpubNavigation.parseNav(
            ByteArrayInputStream(xml.toByteArray()),
            "OPS/nav.xhtml",
        )
        assertEquals("outside.xhtml", titles.keys.single())
    }
}
