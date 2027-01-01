package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
import org.junit.Test

/** Shared whitespace normalization used by streaming text and EPUB tables. */
class EpubWhitespaceTest {
    @Test
    fun collapseMatchesHtmlWhitespaceRules() {
        assertEquals("", collapse(null))
        assertEquals(" a b ", collapse("  a \n\t b  "))
        assertEquals("a b", collapse("a b"))
        assertEquals("a\u00a0b", collapse("a\u00a0b"))
    }

    @Test
    fun tableBuilderUsesTheSameWhitespaceNormalization() {
        val builder = EpubTableBuilder()
        builder.startRow()
        builder.startCell(header = false, colSpan = 1, rowSpan = 1)
        builder.appendText("  cell\n value  ")
        builder.endCell()
        builder.endRow()

        val table = builder.finish()
        assertEquals("cell value", table?.plainText)
    }
}
