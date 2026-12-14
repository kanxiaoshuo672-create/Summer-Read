package com.dsh.watchreader.imports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferNamesTest {
    @Test
    fun acceptsOnlyTxtAndEpubCaseInsensitively() {
        assertTrue(TransferNames.isSupported("a.txt"))
        assertTrue(TransferNames.isSupported("A.EPUB"))
        assertFalse(TransferNames.isSupported("a.pdf"))
        assertFalse(TransferNames.isSupported("a.txt.exe"))
        assertFalse(TransferNames.isSupported(""))
    }

    @Test
    fun stripsDirectoriesAndControlCharacters() {
        assertEquals("a.txt", TransferNames.clean("../a.txt"))
        assertEquals("a.txt", TransferNames.clean("..\\a.txt"))
        assertEquals("baz.epub", TransferNames.clean("foo/bar/baz.epub"))
        assertEquals("a_b.txt", TransferNames.clean("a\u0001b.txt"))
        assertEquals("ab.txt", TransferNames.clean("a\tb.txt"))
        assertEquals("a.txt", TransferNames.clean("  a.txt  "))
        assertEquals("caf\u00e9.txt", TransferNames.clean("cafe\u0301.txt"))
    }

    @Test
    fun rejectsEmptyDotsAndDotFiles() {
        assertNull(TransferNames.clean(null))
        assertNull(TransferNames.clean(""))
        assertNull(TransferNames.clean("   "))
        assertNull(TransferNames.clean("."))
        assertNull(TransferNames.clean(".."))
        assertNull(TransferNames.clean("/tmp/"))
        assertNull(TransferNames.clean(".hidden.txt"))
    }

    @Test
    fun firstPrefersNonEmptyPrimaryValue() {
        assertEquals("a", TransferNames.first("a", "b"))
        assertEquals("b", TransferNames.first("", "b"))
        assertEquals("b", TransferNames.first(null, "b"))
        assertNull(TransferNames.first(null, null))
    }
}
