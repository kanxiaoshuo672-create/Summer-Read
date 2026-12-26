package com.dsh.watchreader

import com.dsh.watchreader.engine.ChineseTypography
import com.dsh.watchreader.engine.EpubTableLayout
import com.dsh.watchreader.epub.EpubStyleResolver
import com.dsh.watchreader.epub.EpubTableBuilder
import com.dsh.watchreader.epub.EpubHtmlNode
import com.dsh.watchreader.epub.InlineSpanKind
import com.dsh.watchreader.epub.InlineSpanRange
import com.dsh.watchreader.epub.InlineStyleTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host-JVM contracts around EPUB Chinese typography.
 *
 * Android's mockable `android.jar` has no working SpannableStringBuilder/StaticLayout,
 * so real XHTML parsing, span clipping and rendered layout are exercised by
 * `DeviceSmokeRunner.smokeEpubChineseTypography()` on a device. These tests keep the
 * punctuation tables, CSS resolver, inline span ranges and table model honest on the
 * host without replacing the production typography implementation.
 */
class EpubChineseTypographyTest {
    @Test
    fun requiredChinesePunctuationIsClassified() {
        val noStart = "，。、！？：；”’）》】）〕〉」』〗〙〛…‥⋯％‰℃￥．～·—,!?;:%)]}］｝〞〟"
        val noEnd = "“‘（《【〔〈「『〖〘〚([{［｛〝"
        for (ch in noStart) assertTrue("$ch 不应出现在行首", ChineseTypography.forbiddenStart(ch.code))
        for (ch in noEnd) assertTrue("$ch 不应出现在行尾", ChineseTypography.forbiddenEnd(ch.code))
        assertFalse(ChineseTypography.forbiddenStart('“'.code))
        assertFalse(ChineseTypography.forbiddenEnd('，'.code))
        assertFalse(ChineseTypography.forbiddenEnd('A'.code))
    }

    @Test
    fun cssTypographyPropertiesSurviveStyleResolution() {
        val paragraph = node(
            "p",
            style = "text-indent: 3em; text-align: center; line-height: 1.8; " +
                "letter-spacing: 0.05em; word-spacing: 2px; font-size: 1.2em; " +
                "font-family: 'Source Han Serif', serif; white-space: pre-wrap; " +
                "padding-left: 1em; padding-right: 0.5em; padding-top: 0.2em; padding-bottom: 0.3em",
        )
        val style = EpubStyleResolver.computed(paragraph, emptyMap(), emptyList())
        assertEquals("3em", style["text-indent"])
        assertEquals("center", style["text-align"])
        assertEquals("1.8", style["line-height"])
        assertEquals("0.05em", style["letter-spacing"])
        assertEquals("2px", style["word-spacing"])
        assertEquals("1.2em", style["font-size"])
        assertEquals("'source han serif', serif", style["font-family"])
        assertEquals("pre-wrap", style["white-space"])
        assertEquals("1em", style["padding-left"])
        assertEquals("0.5em", style["padding-right"])
        assertEquals("0.2em", style["padding-top"])
        assertEquals("0.3em", style["padding-bottom"])
    }

    @Test
    fun missingCssIndentStaysNullSoTheReaderDefaultCanApplyOnce() {
        val missing = EpubStyleResolver.computedStyle(node("p"), null, emptyList())
        assertNull("未声明 text-indent 时必须留给阅读器默认缩进", missing["text-indent"])
        val explicit = EpubStyleResolver.computedStyle(
            node("p", style = "text-indent: 0"),
            null,
            emptyList(),
        )
        assertEquals("0", explicit["text-indent"])
    }

    @Test
    fun inlineBoldItalicUnderlineSizeFamilyAndVerticalAlignRangesAreStable() {
        val ranges = ArrayList<InlineSpanRange>()
        val tracker = InlineStyleTracker { ranges.add(it) }
        tracker.append(0, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.append(
            2,
            exactStyle = 2,
            underlined = true,
            fontScale = 1.25f,
            fontFamily = "Missing Font",
            verticalAlign = "super",
        )
        tracker.append(6, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.finish(9)

        assertEquals(
            listOf(0 to 2, 2 to 6, 6 to 9),
            ranges.filter { it.kind == InlineSpanKind.BOLD_ITALIC }.map { it.start to it.end },
        )
        assertEquals(listOf(2 to 6), ranges.filter { it.kind == InlineSpanKind.UNDERLINE }.map { it.start to it.end })
        val size = ranges.single { it.kind == InlineSpanKind.RELATIVE_SIZE }
        assertEquals(2 to 6, size.start to size.end)
        assertEquals(1.25f, size.scale, 0.0001f)
        val family = ranges.single { it.kind == InlineSpanKind.FONT_FAMILY }
        assertEquals(2 to 6, family.start to family.end)
        assertEquals("Missing Font", family.value)
        val superscript = ranges.single { it.kind == InlineSpanKind.VERTICAL_ALIGN }
        assertEquals(2 to 6, superscript.start to superscript.end)
        assertEquals("super", superscript.value)
    }

    @Test
    fun tableModelRetainsChinesePunctuationAndCharacterCounts() {
        val builder = EpubTableBuilder()
        builder.startRow()
        builder.startCell(header = true, colSpan = 1, rowSpan = 1)
        builder.appendText("表头，中文！")
        builder.endCell()
        builder.startCell(header = true, colSpan = 1, rowSpan = 1)
        builder.appendText("第二列。")
        builder.endCell()
        builder.startRow()
        builder.startCell(header = false, colSpan = 1, rowSpan = 1)
        builder.appendText("内容，A！")
        builder.endCell()
        builder.startCell(header = false, colSpan = 1, rowSpan = 1)
        builder.appendText("B；中文。")
        builder.endCell()
        val table = requireNotNull(builder.finish())

        assertEquals(2, table.columnCount)
        assertEquals(4, table.cellCount)
        val expected = "表头，中文！\n第二列。\n内容，A！\nB；中文。"
        assertEquals(expected, table.plainText)
        assertEquals(expected.length, table.plainText.length)
        assertEquals("内容，A！", table.rows[1].cells[0].text)
        assertEquals("B；中文。", table.rows[1].cells[1].text)
    }

    @Test
    fun wideTableCrossesTheDegradedLayoutThresholdWithoutLosingCells() {
        val builder = EpubTableBuilder()
        builder.startRow()
        repeat(8) { index ->
            builder.startCell(header = false, colSpan = 1, rowSpan = 1)
            builder.appendText("列${index + 1}，")
            builder.endCell()
        }
        val table = requireNotNull(builder.finish())
        assertEquals(8, table.columnCount)
        assertTrue(
            "超过 ${EpubTableLayout.MAX_GRID_COLUMNS} 列才允许降级",
            table.columnCount > EpubTableLayout.MAX_GRID_COLUMNS,
        )
        assertEquals(8, table.cellCount)
        assertEquals(8, table.rows.single().cells.size)
        assertTrue(table.plainText.contains("列8，"))
    }

    private fun node(tag: String, style: String? = null): EpubHtmlNode = EpubHtmlNode(tag, null).apply {
        if (style != null) attrs["style"] = style
    }
}
