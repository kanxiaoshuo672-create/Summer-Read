package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubCssParserTest {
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
        assertTrue(EpubCssParser.declarations("font-size: 12px").isEmpty())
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
    }
}
