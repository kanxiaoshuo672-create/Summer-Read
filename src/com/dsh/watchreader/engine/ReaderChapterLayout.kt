package com.dsh.watchreader.engine

import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.ChineseTypography
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.LeadingMarginSpan
import java.util.Locale

/** Measures display blocks and maps scroll positions to chapter character offsets. */
internal class ReaderChapterLayout(
    private val unit: Float,
    private val highlightColor: Int,
    book: Book,
    chapter: Chapter,
    chapterIndex: Int,
    private val contentWidth: Int,
    private val contentHeight: Int,
    private val bodyPaint: TextPaint,
    private val headingPaints: Array<TextPaint>,
    private val lineSpacingPercent: Int,
    private val cleanText: Boolean,
    private val searchOffset: Int,
    private val searchLength: Int,
    checkCancelled: () -> Unit,
) {
    @JvmField val blocks: List<Block> = ArrayList<Block>().apply {
        if (chapterIndex > 0) {
            add(Block.navPrev("‹ 上一章 · ${book.chapterTitle(chapterIndex - 1)}"))
        }
        addAll(chapter.blocks)
        if (chapterIndex + 1 < book.chapterCount()) {
            add(Block.navNext("下一章 · ${book.chapterTitle(chapterIndex + 1)} ›"))
        } else {
            add(Block.end())
        }
    }
    private val tops = IntArray(blocks.size)
    private val charOffsets = IntArray(blocks.size)
    @JvmField val totalHeight: Int
    val chapterChars = chapter.chars

    init {
        val gap = (unit * 7f).toInt()
        var y = 0
        var chars = 0
        for (i in blocks.indices) {
            checkCancelled()
            val block = blocks[i]
            tops[i] = y
            charOffsets[i] = chars
            when (block.type) {
                Block.TEXT, Block.HEADING -> {
                    y += maxOf(0, Math.round(cssLength(block.marginTop, bodyPaint.textSize, contentWidth)))
                    val text = block.text!!
                    val layout = buildText(block, text, chars, checkCancelled)
                    block.layout = layout
                    block.height = layout.height
                    if (block.type == Block.HEADING) {
                        y += Math.round(unit * 6f)
                        block.height += Math.round(unit * 4f)
                    }
                    tops[i] = y
                    chars += text.length
                }
                Block.IMAGE -> {
                    val bitmap = block.bitmap
                    block.height = if (bitmap != null && bitmap.width > 0) {
                        val height = (bitmap.height * (contentWidth.toFloat() / bitmap.width)).toInt()
                        minOf(height, contentHeight * 2)
                    } else {
                        Math.round(unit * 36f)
                    }
                }
                Block.NAV_PREV, Block.NAV_NEXT -> block.height = (44 * unit).toInt()
                Block.END -> block.height = (36 * unit).toInt()
                else -> block.height = Math.round(unit * 10f)
            }
            y += block.height + gap
            if (block.type == Block.TEXT || block.type == Block.HEADING) {
                y += maxOf(0, Math.round(cssLength(block.marginBottom, bodyPaint.textSize, contentWidth)))
            }
        }
        totalHeight = y
    }

    private fun buildText(block: Block, source: CharSequence, blockOffset: Int, checkCancelled: () -> Unit): StaticLayout {
        val paint = if (block.type == Block.HEADING) headingPaints[block.level.coerceIn(1, 6)] else bodyPaint
        val left = maxOf(0, Math.round(cssLength(block.marginLeft, paint.textSize, contentWidth)))
        val right = maxOf(0, Math.round(cssLength(block.marginRight, paint.textSize, contentWidth)))
        val width = maxOf(20, contentWidth - left - right)
        block.drawLeft = maxOf(0, Math.round(cssLength(block.marginLeft, bodyPaint.textSize, contentWidth)))
        val text = SpannableStringBuilder(source)
        if (searchLength > 0) {
            val start = maxOf(0, searchOffset - blockOffset)
            val end = minOf(text.length, searchOffset + searchLength - blockOffset)
            if (start < end) {
                val highlight = BackgroundColorSpan(highlightColor)
                text.setSpan(highlight, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (text.isNotEmpty()) {
            val defaultIndent = if (block.type == Block.TEXT && cleanText && text[0] != ' ' && text[0] != '\u3000') {
                paint.textSize * 2
            } else {
                0f
            }
            val indent = Math.round(cssLength(block.textIndent, paint.textSize, width, defaultIndent))
            if (indent != 0) {
                text.setSpan(LeadingMarginSpan.Standard(indent, 0), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val typographyIndent = maxOf(0, Math.round(cssLength(block.textIndent, paint.textSize, width)))
        val styled = ChineseTypography.apply(text, paint, maxOf(1, width - typographyIndent), checkCancelled)
        checkCancelled()
        val alignment = block.alignment
        val textAlignment = when {
            block.center || alignment == "center" -> Layout.Alignment.ALIGN_CENTER
            alignment == "right" || alignment == "end" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val builder = StaticLayout.Builder.obtain(styled, 0, styled.length, paint, width)
            .setLineSpacing(0f, maxOf(1.1f, lineSpacingPercent / 100f))
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false)
            .setAlignment(textAlignment)
        if (!block.center && block.type == Block.TEXT && (alignment == null || alignment == "justify")) {
            builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        }
        return builder.build()
    }

    /** Resolves EPUB CSS lengths against the reader font and viewport. */
    private fun cssLength(value: String?, em: Float, width: Int, fallback: Float = 0f): Float {
        if (value == null) return fallback
        var number = value.trim { it <= ' ' }.lowercase(Locale.US)
        return try {
            var multiplier = unit
            when {
                number.endsWith("rem") -> {
                    multiplier = bodyPaint.textSize
                    number = number.substring(0, number.length - 3)
                }
                number.endsWith("em") -> {
                    multiplier = em
                    number = number.substring(0, number.length - 2)
                }
                number.endsWith("px") -> number = number.substring(0, number.length - 2)
                number.endsWith("pt") -> {
                    multiplier *= 4f / 3f
                    number = number.substring(0, number.length - 2)
                }
                number.endsWith("%") -> {
                    multiplier = width / 100f
                    number = number.substring(0, number.length - 1)
                }
            }
            val result = java.lang.Float.parseFloat(number) * multiplier
            if (result.isFinite()) maxOf(-width * .25f, minOf(width * .35f, result)) else fallback
        } catch (_: Exception) {
            fallback
        }
    }

    val maxScroll get() = maxOf(0, totalHeight - contentHeight)

    fun pageDistance(scroll: Float, forward: Boolean): Int {
        val step = (contentHeight * 0.85f).toInt()
        return if (forward) minOf(step, maxScroll - scroll.toInt()) else -minOf(step, scroll.toInt())
    }

    fun top(index: Int): Int = tops[index]

    fun blockOffset(index: Int): Int = charOffsets[index]

    fun findFirst(y: Float): Int {
        var lo = 0
        var hi = tops.lastIndex
        var first = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (tops[mid] <= y) {
                first = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return minOf(first, tops.lastIndex)
    }

    fun charOffsetAt(y: Float): Int {
        if (blocks.isEmpty()) return 0
        val index = findFirst(y)
        val block = blocks[index]
        var offset = charOffsets[index]
        val layout = block.layout
        if ((block.type == Block.TEXT || block.type == Block.HEADING) && layout != null) {
            val local = maxOf(0, (y - tops[index]).toInt())
            offset += layout.getLineStart(layout.getLineForVertical(local))
        }
        return offset
    }

    fun topForOffset(offset: Int): Float {
        // Images and navigation blocks can share an offset. Use the last matching block.
        var low = 0
        var high = charOffsets.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (charOffsets[mid] <= offset) low = mid + 1 else high = mid
        }
        val index = maxOf(0, low - 1)
        val block = blocks[index]
        var y = tops[index].toFloat()
        val layout = block.layout
        if ((block.type == Block.TEXT || block.type == Block.HEADING) && layout != null) {
            val local = maxOf(0, minOf(offset - charOffsets[index], block.text!!.length))
            y += layout.getLineTop(layout.getLineForOffset(local))
        }
        return y
    }
}
