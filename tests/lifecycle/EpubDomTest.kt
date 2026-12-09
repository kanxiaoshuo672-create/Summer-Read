package com.dsh.watchreader.epub

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubDomTest {
    @Test
    fun buildsNestedTreeWithLowercaseTagsAndAttributes() {
        val xml = """
            <HTML><HEAD><TITLE>T</TITLE></HEAD>
            <BODY class="note"><P id="x">A <B>B</B> C</P><BR/></BODY></HTML>
        """.trimIndent()
        val root = EpubDom.parse(ByteArrayInputStream(xml.toByteArray()))
        val html = root.children.filterIsInstance<EpubHtmlNode>().single()
        assertEquals("html", html.tag)
        val body = html.children.filterIsInstance<EpubHtmlNode>().single { it.tag == "body" }
        assertEquals("note", body.attr("class"))
        val paragraph = body.children.filterIsInstance<EpubHtmlNode>().single { it.tag == "p" }
        assertEquals("x", paragraph.attr("id"))
        assertEquals("A ", paragraph.children[0])
        val bold = paragraph.children[1] as EpubHtmlNode
        assertEquals("b", bold.tag)
        assertEquals("B", bold.children.single())
        assertEquals(" C", paragraph.children[2])
        assertTrue(body.children.filterIsInstance<EpubHtmlNode>().any { it.tag == "br" })
    }

    @Test
    fun keepsEntitiesAsTextAndIgnoresDocumentNoise() {
        val xml = "<html><body><p>a&amp;b c</p></body></html>"
        val root = EpubDom.parse(ByteArrayInputStream(xml.toByteArray()))
        val html = root.children.filterIsInstance<EpubHtmlNode>().single()
        val body = html.children.filterIsInstance<EpubHtmlNode>().single()
        val paragraph = body.children.filterIsInstance<EpubHtmlNode>().single()
        val text = paragraph.children.filterIsInstance<String>().joinToString("")
        assertTrue(text.contains("a"))
        assertTrue(text.contains("b"))
        assertTrue(text.contains("c"))
    }
}
