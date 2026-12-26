package com.dsh.watchreader.epub
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.rules.TemporaryFolder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubCssParserTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun parsesDeclarationsAndImportantFlag() {
        val declarations = EpubCssParser.declarations("FONT-WEIGHT: Bold !important; text-indent: 2em;")
        assertEquals(2, declarations.size)
        assertEquals("font-weight", declarations[0].property)
        assertEquals("bold", declarations[0].value)
        assertTrue(declarations[0].important)
        assertEquals("2em", declarations[1].value)
        assertFalse(declarations[1].important)
    }

    @Test fun expandsMarginShorthandAndRejectsInvalidValues() {
        val one = EpubCssParser.declarations("margin: 1em")
        assertEquals(listOf("margin-top", "margin-right", "margin-bottom", "margin-left"), one.map { it.property })
        assertEquals(listOf("1em", "1em", "1em", "1em"), one.map { it.value })

        val four = EpubCssParser.declarations("margin: 1em 2em 3em 4em")
        assertEquals(listOf("1em", "2em", "3em", "4em"), four.map { it.value })

        assertTrue(EpubCssParser.declarations("margin: bogus").isEmpty())
        assertTrue(EpubCssParser.declarations("color: red").isEmpty())
        assertEquals("12px", EpubCssParser.declarations("font-size: 12px").single().value)
        assertEquals("1.6", EpubCssParser.declarations("line-height: 1.6").single().value)
        assertEquals("underline", EpubCssParser.declarations("text-decoration: underline").single().value)
        assertEquals("none", EpubCssParser.declarations("display: none").single().value)
        assertTrue(EpubCssParser.declarations("display: sideways").isEmpty())
    }

    @Test fun parsesRulesSkipsAtRulesAndRemovesComments() {
        val rules = mutableListOf<CssRule>()
        EpubCssParser.parse(
            """
            /* leading comment */
            @import url(extra.css);
            @media screen { p { color: red } }
            p, .note { text-align: center }
            #title { font-style: italic !important }
            """.trimIndent(),
            rules,
        )
        assertEquals(3, rules.size)
        assertEquals(listOf("p"), rules[0].selector.toList())
        assertEquals(1, rules[0].specificity)
        assertEquals(listOf(".note"), rules[1].selector.toList())
        assertEquals(100, rules[1].specificity)
        assertEquals(listOf("#title"), rules[2].selector.toList())
        assertEquals(10000, rules[2].specificity)
        assertTrue(rules[2].declarations.single().important)
    }

    @Test fun rejectsUnsupportedSelectors() {
        assertNull(EpubCssParser.parseSelector("p:first-child", emptyList()))
        assertNull(EpubCssParser.parseSelector("> p", emptyList()))
        assertNull(EpubCssParser.parseSelector("", emptyList()))
        assertEquals(2, EpubCssParser.parseSelector("div p", emptyList())?.specificity)
    }

    @Test fun matchesClassWordsOnTokenBoundariesOnly() {
        assertTrue(EpubCssParser.hasWord("note wide", "note"))
        assertTrue(EpubCssParser.hasWord("note", "note"))
        assertFalse(EpubCssParser.hasWord("notebook", "note"))
        assertFalse(EpubCssParser.hasWord("prefix-note", "note"))
        assertFalse(EpubCssParser.hasWord("", "note"))
    }

    @Test fun validatesKnownPropertyValues() {
        assertTrue(EpubCssParser.validValue("text-align", "justify"))
        assertFalse(EpubCssParser.validValue("text-align", "middle"))
        assertTrue(EpubCssParser.validValue("text-indent", "-1.5em"))
        assertTrue(EpubCssParser.validValue("margin-top", "0"))
        assertTrue(EpubCssParser.validValue("font-style", "inherit"))
        assertFalse(EpubCssParser.validValue("font-weight", "heavy"))
        assertTrue(EpubCssParser.validValue("font-size", "1.2em"))
        assertTrue(EpubCssParser.validValue("font-size", "large"))
        assertFalse(EpubCssParser.validValue("font-size", "huge"))
        assertTrue(EpubCssParser.validValue("line-height", "normal"))
        assertTrue(EpubCssParser.validValue("line-height", "150%"))
        assertFalse(EpubCssParser.validValue("line-height", "auto"))
        assertTrue(EpubCssParser.validValue("text-decoration", "underline line-through"))
        assertFalse(EpubCssParser.validValue("text-decoration", "wavy"))
    }

    @Test(timeout = 5_000)
    fun longUnclosedCommentsDoNotBacktrack() {
        val rules = mutableListOf<CssRule>()
        val source = "/* ".repeat(40_000) + "p { text-indent: 2em; }"
        EpubCssParser.parse(source, rules)
        assertTrue(rules.isEmpty())
    }

    @Test fun ruleBudgetStopsParsingAdditionalRules() {
        val rules = mutableListOf<CssRule>()
        EpubCssParser.parse("p { font-size: 1em } h1 { font-size: 2em }", rules, maxRules = 1)
        assertEquals(1, rules.size)
        assertEquals(listOf("p"), rules.single().selector.toList())
        // maxRules 是“总规则上限”，已有规则不重置预算。
        EpubCssParser.parse("h1 { font-size: 2em }", rules, maxRules = 1)
        assertEquals(1, rules.size)
    }


    @Test fun multipleStyleBlocksShareTheChapterBudget() {
        val archiveFile = files.newFile("archive.epub")
        ZipOutputStream(archiveFile.outputStream()).use { zip -> }
        val rules = mutableListOf<CssRule>()
        val css = buildString {
            repeat(4096) { append("x").append(it).append(" { text-indent: 1em }") }
        }
        val xhtml = "<html><head><style>$css</style>" +
            "<style>p { text-decoration: underline }</style></head></html>"
        val archive = EpubArchive(archiveFile)
        try {
            EpubContentParser(archive) {}.collectCss(
                ByteArrayInputStream(xhtml.toByteArray()),
                "",
                rules,
            )
        } finally {
            archive.close()
        }
        assertEquals(4096, rules.size)
        assertEquals("x0", rules.first().selector.single())
        assertEquals("x4095", rules.last().selector.single())
    }

}
