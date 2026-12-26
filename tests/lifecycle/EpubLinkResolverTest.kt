package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpubLinkResolverTest {
    private val spine = mapOf("OPS/text/ch1.xhtml" to 0, "OPS/text/ch2.xhtml" to 1)

    @Test
    fun distinguishesSameChapterCrossChapterAndFragments() {
        val same = EpubLinkResolver.classify(
            "#note-1", "OPS/text", "OPS/text/ch1.xhtml", 0, spine, noteref = false,
        )
        assertEquals(EpubLinkKind.SAME_CHAPTER, same.kind)
        assertEquals(0, same.targetChapter)
        assertEquals("note-1", same.targetFragment)

        val cross = EpubLinkResolver.classify(
            "ch2.xhtml#part2", "OPS/text", "OPS/text/ch1.xhtml", 0, spine, noteref = false,
        )
        assertEquals(EpubLinkKind.INTERNAL, cross.kind)
        assertEquals(1, cross.targetChapter)
        assertEquals("part2", cross.targetFragment)

        val fromRoot = EpubLinkResolver.classify(
            "/OPS/text/ch2.xhtml", "OPS/text", "OPS/text/ch1.xhtml", 0, spine, noteref = false,
        )
        assertEquals(1, fromRoot.targetChapter)
    }

    @Test
    fun noterefWithFragmentBecomesFootnoteTarget() {
        val resolved = EpubLinkResolver.classify(
            "ch2.xhtml#fn2", "OPS/text", "OPS/text/ch1.xhtml", 0, spine, noteref = true,
        )
        assertEquals(EpubLinkKind.FOOTNOTE, resolved.kind)
        assertEquals(1, resolved.targetChapter)
        assertEquals("fn2", resolved.footnoteTarget)
    }

    @Test
    fun onlyHttpAndHttpsAreExternal() {
        assertEquals(
            EpubLinkKind.EXTERNAL,
            EpubLinkResolver.classify("https://example.com/a", "OPS", "OPS/ch.xhtml", 0, spine, false).kind,
        )
        assertEquals(
            EpubLinkKind.EXTERNAL,
            EpubLinkResolver.classify("HTTP://example.com/a", "OPS", "OPS/ch.xhtml", 0, spine, false).kind,
        )
        for (href in listOf(
            "file:///sdcard/book.txt", "javascript:alert(1)", "data:text/html,x", "mailto:a@b.c",
            "//example.com/a", "ftp://example.com/a", "http:///missing-host", "http://exa mple.com",
        )) {
            assertEquals(
                "must be rejected: $href",
                EpubLinkKind.UNSUPPORTED,
                EpubLinkResolver.classify(href, "OPS", "OPS/ch.xhtml", 0, spine, false).kind,
            )
        }
    }

    @Test
    fun missingSpineTargetAndInvalidCharactersAreUnsupported() {
        assertEquals(
            EpubLinkKind.UNSUPPORTED,
            EpubLinkResolver.classify("ch3.xhtml", "OPS/text", "OPS/text/ch1.xhtml", 0, spine, false).kind,
        )
        assertEquals(
            EpubLinkKind.UNSUPPORTED,
            EpubLinkResolver.classify("ch1.xhtml\u0000#a", "OPS/text", "OPS/text/ch1.xhtml", 0, spine, false).kind,
        )
        val unresolved = EpubLinkSpan(0, 1, "ch3.xhtml", EpubLinkKind.UNSUPPORTED, -1)
        assertNull(unresolved.targetFragment)
    }
}
