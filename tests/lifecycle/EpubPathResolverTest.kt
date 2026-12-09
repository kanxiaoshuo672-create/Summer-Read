package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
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

    @Test fun cannotEscapeArchiveRoot() {
        assertEquals("a.xhtml", EpubPathResolver.resolve("", "../../a.xhtml"))
        assertEquals("x/y.png", EpubPathResolver.resolve("", "/./x/../x/y.png"))
    }

    @Test fun derivesDirectoryNames() {
        assertEquals("OPS", EpubPathResolver.directory("OPS/book.opf"))
        assertEquals("", EpubPathResolver.directory("book.opf"))
        assertEquals("OPS/text", EpubPathResolver.directory("OPS/text/ch.xhtml"))
    }
}
