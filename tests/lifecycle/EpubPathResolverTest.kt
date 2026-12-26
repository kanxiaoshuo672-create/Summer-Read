package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpubPathResolverTest {
    @Test fun resolvesParentSegments() {
        assertEquals("OPS/images/a.png", EpubPathResolver.resolve("OPS/text", "../images/a.png"))
        assertEquals("OPS/text/ch.xhtml", EpubPathResolver.resolve("OPS", "text/ch.xhtml"))
        assertEquals("OPS/ch.xhtml", EpubPathResolver.resolve("OPS", "./ch.xhtml"))
    }

    @Test fun stripsFragmentsAndDecodesEscapes() {
        assertEquals("OPS/ch.xhtml", EpubPathResolver.resolve("OPS", "ch.xhtml#part2"))
        assertEquals("OPS/a b.xhtml", EpubPathResolver.resolve("OPS", "a%20b.xhtml"))
        assertEquals("OPS/a+b.xhtml", EpubPathResolver.resolve("OPS", "a+b.xhtml"))
    }

    @Test fun keepsQueryAndFragmentAsSeparateComponents() {
        val reference = EpubPathResolver.resolveReference(
            "OPS/text",
            "../images/a%20b.png?v=2&mode=full#part%202",
        )
        assertEquals("OPS/images/a b.png", reference.path)
        assertEquals("v=2&mode=full", reference.query)
        assertEquals("part 2", reference.fragment)
        assertEquals("OPS/images/a b.png?v=2&mode=full#part 2", reference.toHref())

        val queryOnly = EpubPathResolver.resolveReference("OPS", "ch.xhtml?cache=1")
        assertEquals("OPS/ch.xhtml", queryOnly.path)
        assertEquals("cache=1", queryOnly.query)
        assertNull(queryOnly.fragment)
    }

    @Test fun cannotEscapeArchiveRoot() {
        assertEquals("a.xhtml", EpubPathResolver.resolve("", "../../a.xhtml"))
        assertEquals("x/y.png", EpubPathResolver.resolve("", "/./x/../x/y.png"))
        assertEquals("secret.txt", EpubPathResolver.resolve("OPS", "..%2F..%2Fsecret.txt"))
    }

    @Test fun invalidEscapesStillDegradeSafely() {
        assertEquals("", EpubPathResolver.resolve("OPS", "\u0000bad.xhtml"))
        assertEquals("", EpubPathResolver.resolve("OPS", "%00bad.xhtml"))
        val malformed = EpubPathResolver.resolveReference("OPS", "bad%zz.xhtml?q=1#f")
        assertEquals("OPS/bad%zz.xhtml", malformed.path)
        assertEquals("q=1", malformed.query)
        assertEquals("f", malformed.fragment)
    }

    @Test fun resolvesFragmentOnlyInsideTheBaseDirectory() {
        val reference = EpubPathResolver.resolveReference("OPS/text", "#sec%201")
        assertEquals("OPS/text", reference.path)
        assertEquals("sec 1", reference.fragment)
    }

    @Test fun derivesDirectoryNames() {
        assertEquals("OPS", EpubPathResolver.directory("OPS/book.opf"))
        assertEquals("", EpubPathResolver.directory("book.opf"))
        assertEquals("OPS/text", EpubPathResolver.directory("OPS/text/ch.xhtml"))
    }
}
