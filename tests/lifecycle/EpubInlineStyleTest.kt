package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inline span policy shared by EPUB paragraph rendering. */
class EpubInlineStyleTest {
    @Test
    fun onlyTheUnderlinedRunsEmitUnderlineRanges() {
        val spans = mutableListOf<InlineSpanRange>()
        val tracker = InlineStyleTracker { spans.add(it) }
        tracker.append(0, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.append(5, exactStyle = 0, underlined = true, fontScale = 1f)
        tracker.append(8, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.finish(10)

        val underlines = spans.filter { it.kind == InlineSpanKind.UNDERLINE }
        assertEquals(1, underlines.size)
        assertEquals(5, underlines.single().start)
        assertEquals(8, underlines.single().end)
        assertEquals(listOf(0 to 10), spans.filter { it.kind == InlineSpanKind.BOLD_ITALIC }.map { it.start to it.end })
    }

    @Test
    fun explicitFontSizeChangeEmitsOneRelativeSizeRangeAndClamps() {
        val spans = mutableListOf<InlineSpanRange>()
        val tracker = InlineStyleTracker { spans.add(it) }
        tracker.append(0, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.append(3, exactStyle = 0, underlined = false, fontScale = 1.25f)
        tracker.append(7, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.append(9, exactStyle = 0, underlined = false, fontScale = 2.5f)
        tracker.finish(12)

        val sizes = spans.filter { it.kind == InlineSpanKind.RELATIVE_SIZE }
        assertEquals(2, sizes.size)
        assertEquals(3, sizes[0].start)
        assertEquals(7, sizes[0].end)
        assertEquals(1.25f, sizes[0].scale, 0.0001f)
        assertEquals(9, sizes[1].start)
        assertEquals(12, sizes[1].end)
        assertEquals(2.5f, sizes[1].scale, 0.0001f)
        assertTrue(EpubFontScale.relative("2.5em", "1em") <= 1.8f)
        assertEquals(0.6f, EpubFontScale.relative("0.2em", "1em"), 0.0001f)
        assertEquals(1.25f, EpubFontScale.relative("1.5em", "1.2em"), 0.0001f)
        assertEquals(1f, EpubFontScale.relative("1.5em", "16px"), 0.0001f)
    }

    @Test
    fun unchangedTextHasNoInlineRangesBeyondTheBaseStyle() {
        val spans = mutableListOf<InlineSpanRange>()
        val tracker = InlineStyleTracker { spans.add(it) }
        tracker.append(0, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.append(4, exactStyle = 0, underlined = false, fontScale = 1f)
        tracker.finish(9)

        assertEquals(1, spans.size)
        assertEquals(InlineSpanKind.BOLD_ITALIC, spans.single().kind)
        assertEquals(0, spans.single().start)
        assertEquals(9, spans.single().end)
    }

    @Test
    fun adjacentSameStyleRunsAreMerged() {
        val spans = mutableListOf<InlineSpanRange>()
        val tracker = InlineStyleTracker { spans.add(it) }
        tracker.append(0, exactStyle = 0, underlined = true, fontScale = 1.2f)
        tracker.append(4, exactStyle = 0, underlined = true, fontScale = 1.2f)
        tracker.append(8, exactStyle = 0, underlined = true, fontScale = 1.2f)
        tracker.finish(12)

        assertEquals(1, spans.count { it.kind == InlineSpanKind.UNDERLINE })
        assertEquals(1, spans.count { it.kind == InlineSpanKind.RELATIVE_SIZE })
        assertEquals(0 to 12, spans.first { it.kind == InlineSpanKind.UNDERLINE }.let { it.start to it.end })
    }
}
