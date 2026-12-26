package com.dsh.watchreader.epub

import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EpubTextCounterTest {
    @Test
    fun skipsTagsStylesAndScriptsButCountsEntitiesAsOneCharacter() {
        val html = """
            <html><head><style>p{color:red}</style></head>
            <body><p>你好 &amp; 世界</p><script>ignore()</script><p> A	B </p></body></html>
        """.trimIndent()
        val count = EpubTextCounter.count(ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
        assertEquals(7L, count)
    }

    @Test
    fun treatsUppercaseStyleTagsAsSkippedContent() {
        val html = "<HTML><BODY>A<STYLE>ignored</STYLE>B</BODY></HTML>"
        val count = EpubTextCounter.count(ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
        assertEquals(2L, count)
    }

    @Test
    fun skipsFootnoteTargetsButStillCountsNoterefMarkers() {
        val html = """
            <html><body>
              <p>正文<a href="#fn1" epub:type="noteref">1</a>继续</p>
              <aside id="fn1" epub:type="footnote"><p>脚注内容</p></aside>
              <p>结束</p>
            </body></html>
        """.trimIndent()
        val count = EpubTextCounter.count(ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
        assertEquals(7L, count)
    }

    @Test
    fun skipsInlineSvgTextSoItMatchesTheChapterParser() {
        val html = "<html><body><p>前</p><svg><text>inside</text></svg><p>后</p></body></html>"
        assertEquals(2L, EpubTextCounter.count(ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))))
    }

    @Test
    fun cancellationIsPropagated() {
        val calls = AtomicInteger()
        val html = "<html><body><p>text</p></body></html>"
        assertThrows(IllegalStateException::class.java) {
            EpubTextCounter.count(ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))) {
                if (calls.incrementAndGet() > 0) throw IllegalStateException("cancelled")
            }
        }
    }
}
