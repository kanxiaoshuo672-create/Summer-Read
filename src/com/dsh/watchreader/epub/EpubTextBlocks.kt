package com.dsh.watchreader.epub

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.UnderlineSpan
import com.dsh.watchreader.Block
import com.dsh.watchreader.Chapter

/** StyleSpan normally ORs with the base font; an exact span also permits normal inside bold headings. */
private class ComputedStyleSpan(private val exactStyle: Int) : StyleSpan(exactStyle) {
    // 绘制/测量时同一章节通常复用同一套 TextPaint，记忆化避免每帧重建 Typeface。
    private var cachedBase: Typeface? = null
    private var cachedFace: Typeface? = null

    private fun apply(paint: TextPaint) {
        val base = paint.typeface
        val face = if (base === cachedBase && cachedFace != null) {
            cachedFace
        } else {
            Typeface.create(base, exactStyle).also {
                cachedBase = base
                cachedFace = it
            }
        }
        paint.typeface = face
        paint.setFakeBoldText(false)
        paint.setTextSkewX(0f)
    }

    override fun updateDrawState(paint: TextPaint) = apply(paint)

    override fun updateMeasureState(paint: TextPaint) = apply(paint)
}

internal class EpubTextBlocks(val chapter: Chapter) {
    val buffer = SpannableStringBuilder()
    var error: String? = null
    var overflow = false
    private var producedChars = 0
    private var inlineSvgChars = 0
    private var blockStyle: ComputedStyle? = null
    private var heading = 0
    private var pendingListMarker: String? = null
    private var pendingListDepth = 0
    private var linkStart = -1
    private var linkHref = ""
    private var linkNoteref = false
    private val inlineSpans = InlineStyleTracker { range -> applyInlineSpan(range) }

    fun append(text: String, style: ComputedStyle, owner: ComputedStyle?, level: Int) {
        if (text.isEmpty() || overflow) return
        if (producedChars + buffer.length + text.length > MAX_CHAPTER_CHARS) {
            overflow = true
            return
        }
        if (buffer.isEmpty()) {
            blockStyle = owner ?: style
            heading = level
            inlineSpans.reset()
        }
        val base = owner ?: blockStyle ?: style
        val scale = EpubFontScale.relative(style.fontSize, base.fontSize)
        val family = style.fontFamily?.takeIf { it.isNotEmpty() && it != base.fontFamily }
        val vertical = style.verticalAlign?.takeIf { it == "super" || it == "sub" }
        inlineSpans.append(
            offset = buffer.length,
            exactStyle = exactStyleOf(style),
            underlined = style.textDecoration?.contains("underline") == true &&
                base.textDecoration?.contains("underline") != true,
            fontScale = scale,
            fontFamily = family,
            verticalAlign = vertical,
        )
        buffer.append(text) // CSS indentation never inserts characters into the searchable text.
    }

    fun anchor(id: String) {
        if (id.isEmpty() || id in chapter.anchors) return
        chapter.anchors[id] = chapter.chars + buffer.length
    }

    fun setListMarker(marker: String, depth: Int) {
        if (marker.isEmpty()) return
        pendingListMarker = marker
        pendingListDepth = depth.coerceAtLeast(1)
    }

    fun clearListMarker() {
        pendingListMarker = null
        pendingListDepth = 0
    }

    fun beginLink(href: String, noteref: Boolean) {
        if (linkStart >= 0) return
        linkStart = chapter.chars + buffer.length
        linkHref = href
        linkNoteref = noteref
    }

    fun endLink() {
        if (linkStart < 0) return
        val end = chapter.chars + buffer.length
        if (end > linkStart && chapter.links.size < MAX_LINKS_PER_CHAPTER) {
            chapter.links.add(
                EpubLinkSpan(
                    start = linkStart,
                    end = end,
                    href = linkHref,
                    noteref = linkNoteref,
                ),
            )
        }
        linkStart = -1
        linkHref = ""
        linkNoteref = false
    }

    fun closeLinks() {
        endLink()
    }

    fun addTable(table: EpubTable, style: ComputedStyle) {
        if (overflow || table.isEmpty) return
        val length = table.plainText.length
        if (producedChars + length > MAX_CHAPTER_CHARS || chapter.blocks.size >= MAX_CHAPTER_BLOCKS) {
            overflow = true
            return
        }
        val block = Block.table(table)
        applyBlockStyle(block, style)
        chapter.blocks.add(block)
        chapter.chars += length
        producedChars += length
    }

    fun addInlineSvg(xml: String, baseDir: String) {
        if (overflow || xml.isEmpty() || chapter.blocks.size >= MAX_CHAPTER_BLOCKS) {
            if (chapter.blocks.size >= MAX_CHAPTER_BLOCKS) overflow = true
            return
        }
        if (inlineSvgChars + xml.length > MAX_INLINE_SVG_TOTAL_CHARS) return
        inlineSvgChars += xml.length
        chapter.blocks.add(Block.inlineSvg(xml, baseDir))
    }

    fun flush() {
        if (overflow && buffer.isEmpty()) return
        // Adjacent text with the same style shares one span. Different attributes
        // are tracked independently so a bold change does not split a size span.
        inlineSpans.finish(buffer.length)
        // 直接用字符扫描判断“这一块有没有正文”，避免为每个段落先 toString()
        // 复制一份完整字符串（大章节下是成百上千次无谓分配）。
        if (hasVisibleText(buffer) && chapter.blocks.size < MAX_CHAPTER_BLOCKS) {
            val copy = SpannableStringBuilder(buffer)
            val block = if (heading > 0) Block.heading(copy, heading) else Block.text(copy)
            blockStyle?.let { applyBlockStyle(block, it) }
            pendingListMarker?.let {
                block.listMarker = it
                block.listDepth = pendingListDepth
            }
            pendingListMarker = null
            pendingListDepth = 0
            chapter.blocks.add(block)
            chapter.chars += copy.length
            producedChars += copy.length
        } else if (hasVisibleText(buffer)) {
            overflow = true
        }
        buffer.clear()
        buffer.clearSpans()
        blockStyle = null
        heading = 0
    }

    private fun applyInlineSpan(range: InlineSpanRange) {
        when (range.kind) {
            InlineSpanKind.BOLD_ITALIC -> buffer.setSpan(
                ComputedStyleSpan(range.style), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            InlineSpanKind.UNDERLINE -> buffer.setSpan(
                UnderlineSpan(), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            InlineSpanKind.RELATIVE_SIZE -> buffer.setSpan(
                RelativeSizeSpan(range.scale), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            InlineSpanKind.FONT_FAMILY -> range.value?.let {
                buffer.setSpan(
                    EpubFontFamilySpan(it), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            InlineSpanKind.VERTICAL_ALIGN -> when (range.value) {
                "super" -> buffer.setSpan(
                    SuperscriptSpan(), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                "sub" -> buffer.setSpan(
                    SubscriptSpan(), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
    }
}
