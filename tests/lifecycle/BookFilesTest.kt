package com.dsh.watchreader.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookFilesTest {
    @Test fun acceptsOnlyTxtAndEpubCaseInsensitively() {
        assertTrue(BookFiles.supports("book.txt"))
        assertTrue(BookFiles.supports("BOOK.TXT"))
        assertTrue(BookFiles.supports("novel.epub"))
        assertTrue(BookFiles.supports("小说.EPUB"))
    }

    @Test fun rejectsOtherAndDisguisedExtensions() {
        assertFalse(BookFiles.supports("book.pdf"))
        assertFalse(BookFiles.supports("book.txt.zip"))
        assertFalse(BookFiles.supports("book"))
        assertFalse(BookFiles.supports(""))
    }
}
