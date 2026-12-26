package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class EpubStyleResolverTest {
    @Test
    fun idWinsOverClassAndDescendantSelectorsMatchAncestors() {
        val div = node("div", null)
        val paragraph = node("p", div, "class" to "note", "id" to "title")
        div.children.add(paragraph)
        val rules = parse(
            """
            p { text-indent: 2em; }
            .note { font-weight: normal; }
            #title { font-weight: bold; }
            p.note { font-style: italic; }
            div p { text-align: center; }
            """,
        )
        val style = EpubStyleResolver.computed(paragraph, emptyMap(), rules)
        assertEquals("700", style["font-weight"])
        assertEquals("italic", style["font-style"])
        assertEquals("center", style["text-align"])
        assertEquals("2em", style["text-indent"])
    }

    @Test
    fun importantBeatsHigherSpecificityAndInlineStyleBeatsAuthorRules() {
        val paragraph = node("p", null, "class" to "note", "id" to "title")
        val rules = parse(
            """
            .note { font-weight: bold !important; }
            #title { font-weight: normal; }
            """,
        )
        assertEquals("700", EpubStyleResolver.computed(paragraph, emptyMap(), rules)["font-weight"])
        val inline = node("p", null, "style" to "font-weight: bold")
        val inlineRules = parse("p { font-weight: normal; }")
        assertEquals("700", EpubStyleResolver.computed(inline, emptyMap(), inlineRules)["font-weight"])
    }

    @Test
    fun semanticDefaultsAndInheritanceMatchTheLegacyCascade() {
        val paragraph = node("p", null)
        val bold = node("b", paragraph)
        paragraph.children.add(bold)
        val inherited = EpubStyleResolver.computed(
            bold,
            mapOf("font-weight" to "400", "font-style" to "italic"),
            emptyList(),
        )
        assertEquals("700", inherited["font-weight"])
        assertEquals("italic", inherited["font-style"])

        val heading = node("h2", null)
        assertEquals("700", EpubStyleResolver.computed(heading, emptyMap(), emptyList())["font-weight"])
    }

    @Test
    fun explicitInitialUnsetAndMissingParagraphHintsAreHandled() {
        val paragraph = node("p", null, "style" to "text-indent: initial")
        val style = EpubStyleResolver.computed(
            paragraph,
            mapOf("text-align" to "end"),
            emptyList(),
        )
        assertEquals("0", style["text-indent"])
        assertEquals("end", style["text-align"])

        val unset = node("p", null, "style" to "font-style: unset")
        assertEquals("italic", EpubStyleResolver.computed(
            unset,
            mapOf("font-style" to "italic"),
            emptyList(),
        )["font-style"])
    }

    @Test
    fun bolderAndLighterResolveAgainstTheInheritedWeight() {
        val bolder = node("span", null, "style" to "font-weight: bolder")
        assertEquals("700", EpubStyleResolver.computed(
            bolder,
            mapOf("font-weight" to "400"),
            emptyList(),
        )["font-weight"])
        val lighter = node("span", null, "style" to "font-weight: lighter")
        assertEquals("100", EpubStyleResolver.computed(
            lighter,
            mapOf("font-weight" to "400"),
            emptyList(),
        )["font-weight"])
    }

    @Test
    fun classMatchingUsesTokenBoundaries() {
        val paragraph = node("p", null, "class" to "notebook")
        val rules = parse(".note { font-weight: bold; }")
        val style = EpubStyleResolver.computed(paragraph, emptyMap(), rules)
        assertFalse("token boundary must not match a prefix", style["font-weight"] == "700")
    }

    @Test
    fun newTypographyPropertiesInheritAndDisplayDoesNot() {
        val body = node("body", null, "style" to "font-size: 1.2em; line-height: 1.6; text-decoration: underline; display: block")
        val paragraph = node("p", body)
        body.children.add(paragraph)
        val bodyStyle = EpubStyleResolver.computed(body, emptyMap(), emptyList())
        val style = EpubStyleResolver.computed(paragraph, bodyStyle, emptyList())
        assertEquals("1.2em", style["font-size"])
        assertEquals("1.6", style["line-height"])
        assertEquals("underline", style["text-decoration"])
        assertEquals("inline", style["display"])
    }

    @Test
    fun cssFontSizeAndLineHeightCanBeOverriddenPerElement() {
        val rules = parse(".lead { font-size: 1.5em; line-height: 180% } h2 { font-size: 2em }")
        val paragraph = node("p", null, "class" to "lead")
        val style = EpubStyleResolver.computed(paragraph, emptyMap(), rules)
        assertEquals("1.5em", style["font-size"])
        assertEquals("180%", style["line-height"])
        assertEquals("2em", EpubStyleResolver.computed(node("h2", null), emptyMap(), rules)["font-size"])
    }

    @Test
    fun newTypographyPropertiesFollowInheritanceRules() {
        val body = node(
            "body", null,
            "style" to "font-family: 'Source Han Serif', serif; letter-spacing: 0.05em; " +
                "word-spacing: 2px; white-space: pre-wrap; vertical-align: super; padding-left: 2em",
        )
        val paragraph = node("p", body)
        val bodyStyle = EpubStyleResolver.computed(body, emptyMap(), emptyList())
        val style = EpubStyleResolver.computed(paragraph, bodyStyle, emptyList())
        assertEquals("'source han serif', serif", style["font-family"])
        assertEquals("0.05em", style["letter-spacing"])
        assertEquals("2px", style["word-spacing"])
        assertEquals("pre-wrap", style["white-space"])
        assertEquals("baseline", style["vertical-align"])
        assertEquals("0", style["padding-left"])
    }

    @Test
    fun paddingShorthandAndLonghandUseDeclarationOrder() {
        val leadingLonghand = EpubStyleResolver.computed(
            node("p", null, "style" to "padding-left: 2em; padding: 1em"),
            emptyMap(),
            emptyList(),
        )
        assertEquals("1em", leadingLonghand["padding-left"])
        assertEquals("1em", leadingLonghand["padding-right"])
        val trailingLonghand = EpubStyleResolver.computed(
            node("p", null, "style" to "padding: 1em; padding-left: 2em"),
            emptyMap(),
            emptyList(),
        )
        assertEquals("2em", trailingLonghand["padding-left"])
        assertEquals("1em", trailingLonghand["padding-top"])
    }

    @Test
    fun headingLevelIsOnlyH1ToH6() {
        assertEquals(1, EpubStyleResolver.headingLevel("h1"))
        assertEquals(6, EpubStyleResolver.headingLevel("h6"))
        assertEquals(0, EpubStyleResolver.headingLevel("h7"))
        assertEquals(0, EpubStyleResolver.headingLevel("p"))
    }

    private fun node(
        tag: String,
        parent: EpubHtmlNode?,
        vararg attributes: Pair<String, String>,
    ): EpubHtmlNode = EpubHtmlNode(tag, parent).apply {
        for ((name, value) in attributes) attrs[name] = value
    }

    private fun parse(css: String): List<CssRule> {
        val rules = mutableListOf<CssRule>()
        EpubCssParser.parse(css, rules)
        return rules
    }
}
