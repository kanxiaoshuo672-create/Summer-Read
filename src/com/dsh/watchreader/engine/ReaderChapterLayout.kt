package com.dsh.watchreader.engine

import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.epub.EpubFontFamilySpan
import com.dsh.watchreader.epub.EpubLinkSpan
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.UnderlineSpan
import java.util.Locale

/** Measures display blocks and maps scroll positions to chapter character offsets. */
internal class ReaderChapterLayout(
    private val unit: Float,
    private val highlightColor: Int,
    private val book: Book,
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
        chapter.error?.let { add(Block.notice("⚠ $it")) }
        if (chapterIndex + 1 < book.chapterCount()) {
            add(Block.navNext("下一章 · ${book.chapterTitle(chapterIndex + 1)} ›"))
        } else {
            add(Block.end())
        }
    }
    private val tops = IntArray(blocks.size)
    private val charOffsets = IntArray(blocks.size)
    private val links: List<EpubLinkSpan> = chapter.links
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
                    y += maxOf(0, Math.round(cssLength(block.marginTop, bodyPaint.textSize, contentWidth))) +
                        maxOf(0, Math.round(cssLength(block.paddingTop, bodyPaint.textSize, contentWidth)))
                    val text = block.text!!
                    val layout = buildText(block, text, chars, checkCancelled)
                    block.layout = layout
                    block.height = layout.height
                    if (block.type == Block.HEADING) {
                        y += Math.round(unit * 6f)
                        block.height += Math.round(unit * 4f)
                    }
                    tops[i] = y
                    if (!block.notice) chars += text.length
                }
                Block.TABLE -> {
                    y += maxOf(0, Math.round(cssLength(block.marginTop, bodyPaint.textSize, contentWidth))) +
                        maxOf(0, Math.round(cssLength(block.paddingTop, bodyPaint.textSize, contentWidth)))
                    val table = block.table
                    if (table != null) {
                        val tableLayout = EpubTableLayout.measure(
                            table, bodyPaint, contentWidth, unit,
                            maxOf(1.1f, lineSpacingPercent / 100f), checkCancelled,
                        )
                        block.tableLayout = tableLayout
                        block.height = tableLayout.height
                        tops[i] = y
                        chars += table.plainText.length
                    } else {
                        block.height = 0
                        tops[i] = y
                    }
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
            if (block.type == Block.TEXT || block.type == Block.HEADING || block.type == Block.TABLE) {
                y += maxOf(0, Math.round(cssLength(block.marginBottom, bodyPaint.textSize, contentWidth))) +
                    maxOf(0, Math.round(cssLength(block.paddingBottom, bodyPaint.textSize, contentWidth)))
            }
        }
        totalHeight = y
    }

    private fun buildText(block: Block, source: CharSequence, blockOffset: Int, checkCancelled: () -> Unit): StaticLayout {
        val basePaint = if (block.type == Block.HEADING) headingPaints[block.level.coerceIn(1, 6)] else bodyPaint
        val baseStyle = basePaint.typeface?.style ?: Typeface.NORMAL
        val customFont = (book as? EpubBook)?.fontTypeface(block.fontFamily)
        var paint = if (customFont == null) {
            basePaint
        } else {
            try {
                TextPaint(basePaint).apply { typeface = Typeface.create(customFont, baseStyle) }
            } catch (_: Exception) {
                basePaint
            }
        }
        val listIndent = if (block.listMarker == null) 0 else {
            Math.round(unit * 18f * block.listDepth.coerceAtLeast(1))
        }
        val left = maxOf(0, Math.round(cssLength(block.marginLeft, paint.textSize, contentWidth))) +
            maxOf(0, Math.round(cssLength(block.paddingLeft, paint.textSize, contentWidth))) + listIndent
        val right = maxOf(0, Math.round(cssLength(block.marginRight, paint.textSize, contentWidth))) +
            maxOf(0, Math.round(cssLength(block.paddingRight, paint.textSize, contentWidth)))
        val width = maxOf(20, contentWidth - left - right)
        block.drawLeft = left
        val text = SpannableStringBuilder(source)
        if (searchLength > 0) {
            val start = maxOf(0, searchOffset - blockOffset)
            val end = minOf(text.length, searchOffset + searchLength - blockOffset)
            if (start < end) {
                val highlight = BackgroundColorSpan(highlightColor)
                text.setSpan(highlight, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (text.isNotEmpty() && block.underline) {
            text.setSpan(UnderlineSpan(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val fontScale = cssFontScale(block.fontSize, paint.textSize)
        if (text.isNotEmpty() && fontScale != 1f) {
            text.setSpan(RelativeSizeSpan(fontScale), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
        applyLinkSpans(text, blockOffset)
        resolveFamilySpans(text)
        val letterSpacing = cssLetterSpacing(block.letterSpacing, paint.textSize)
        val wordSpacing = cssWordSpacing(block.wordSpacing, paint.textSize)
        if (letterSpacing != null || wordSpacing != null) {
            val adjusted = TextPaint(paint)
            if (letterSpacing != null) adjusted.letterSpacing = letterSpacing
            if (wordSpacing != null) adjusted.wordSpacing = wordSpacing
            paint = adjusted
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
        // 用户行距是下限，书籍 line-height 只能在用户设置之上增加，不能把正文压得更密。
        val lineMultiplier = maxOf(1.1f, lineSpacingPercent / 100f, cssLineMultiplier(block.lineHeight, paint.textSize))
        val builder = StaticLayout.Builder.obtain(styled, 0, styled.length, paint, width)
            .setLineSpacing(0f, lineMultiplier)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false)
            .setAlignment(textAlignment)
        if (!block.center && block.type == Block.TEXT && (alignment == null || alignment == "justify")) {
            builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        }
        return builder.build()
    }

    private fun applyLinkSpans(text: SpannableStringBuilder, blockOffset: Int) {
        if (links.isEmpty() || text.isEmpty()) return
        val blockEnd = blockOffset + text.length
        for (link in links) {
            if (link.end <= blockOffset) continue
            if (link.start >= blockEnd) break
            val start = maxOf(0, link.start - blockOffset)
            val end = minOf(text.length, link.end - blockOffset)
            if (start < end) {
                text.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun resolveFamilySpans(text: SpannableStringBuilder) {
        if (text.isEmpty()) return
        val spans = text.getSpans(0, text.length, EpubFontFamilySpan::class.java)
        for (span in spans) {
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            if (start < 0 || end <= start) continue
            val face = (book as? EpubBook)?.fontTypeface(span.family)
            if (face != null) {
                text.setSpan(EpubFontFamilySpan(span.family, face), start, end, flags)
            }
        }
    }

    /** CSS font-size → RelativeSizeSpan 比例；用户字号仍是基准，书籍只能相对缩放。 */
    private fun cssFontScale(value: String?, base: Float): Float {
        if (value == null || base <= 0f) return 1f
        val text = value.trim { it <= ' ' }.lowercase(Locale.US)
        val scale = try {
            when {
                text == "xx-small" -> .6f
                text == "x-small" -> .7f
                text == "small" -> .85f
                text == "medium" -> 1f
                text == "large" -> 1.15f
                text == "x-large" -> 1.3f
                text == "xx-large" -> 1.5f
                text == "smaller" -> .85f
                text == "larger" -> 1.2f
                text.endsWith("rem") -> text.dropLast(3).toFloat()
                text.endsWith("em") -> text.dropLast(2).toFloat()
                text.endsWith("%") -> text.dropLast(1).toFloat() / 100f
                text.endsWith("px") -> text.dropLast(2).toFloat() * unit / base
                text.endsWith("pt") -> text.dropLast(2).toFloat() * unit * 4f / 3f / base
                else -> 1f
            }
        } catch (_: Exception) {
            1f
        }
        return if (scale.isFinite()) scale.coerceIn(.6f, 1.8f) else 1f
    }

    /** CSS line-height → StaticLayout 行距倍数；normal/非法值回落到 1。 */
    private fun cssLineMultiplier(value: String?, base: Float): Float {
        if (value == null || base <= 0f) return 1f
        val text = value.trim { it <= ' ' }.lowercase(Locale.US)
        if (text == "normal") return 1f
        val multiplier = try {
            when {
                text.endsWith("rem") -> text.dropLast(3).toFloat()
                text.endsWith("em") -> text.dropLast(2).toFloat()
                text.endsWith("%") -> text.dropLast(1).toFloat() / 100f
                text.endsWith("px") -> text.dropLast(2).toFloat() * unit / base
                text.endsWith("pt") -> text.dropLast(2).toFloat() * unit * 4f / 3f / base
                else -> text.toFloat()
            }
        } catch (_: Exception) {
            1f
        }
        return if (multiplier.isFinite()) multiplier.coerceIn(1f, 2.8f) else 1f
    }

    /** CSS letter-spacing is a Paint.em ratio; unsupported lengths safely fall back. */
    private fun cssLetterSpacing(value: String?, fontSize: Float): Float? {
        if (value == null || fontSize <= 0f) return null
        val raw = cssRelativeLength(value, fontSize) ?: return null
        return (raw / fontSize).takeIf { it.isFinite() }?.coerceIn(-.2f, 1.2f)
    }

    /** Android word spacing is in pixels. */
    private fun cssWordSpacing(value: String?, fontSize: Float): Float? {
        if (value == null || fontSize <= 0f) return null
        val raw = cssRelativeLength(value, fontSize) ?: return null
        return raw.takeIf { it.isFinite() }?.coerceIn(-.5f * fontSize, fontSize * 4f)
    }

    private fun cssRelativeLength(value: String?, fontSize: Float): Float? {
        if (value == null) return null
        var text = value.trim { it <= ' ' }.lowercase(Locale.US)
        if (text == "normal") return null
        return try {
            val multiplier = when {
                text.endsWith("rem") -> {
                    text = text.dropLast(3)
                    bodyPaint.textSize
                }
                text.endsWith("em") -> {
                    text = text.dropLast(2)
                    fontSize
                }
                text.endsWith("px") -> {
                    text = text.dropLast(2)
                    unit
                }
                text.endsWith("pt") -> {
                    text = text.dropLast(2)
                    unit * 4f / 3f
                }
                else -> return null
            }
            val result = text.toFloat() * multiplier
            if (result.isFinite()) result else null
        } catch (_: Exception) {
            null
        }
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

    /** Horizontal hit-test offset; table/binary blocks map to their starting char. */
    fun charOffsetAt(x: Float, y: Float): Int {
        if (blocks.isEmpty()) return 0
        val index = findFirst(y)
        val block = blocks[index]
        var offset = charOffsets[index]
        val layout = block.layout
        if ((block.type == Block.TEXT || block.type == Block.HEADING) && layout != null && layout.height > 0) {
            val localY = (y - tops[index]).toInt().coerceIn(0, layout.height - 1)
            val line = layout.getLineForVertical(localY)
            val localX = x - block.drawLeft
            offset += layout.getOffsetForHorizontal(line, localX)
        }
        return offset
    }

    fun linkAt(x: Float, y: Float): EpubLinkSpan? {
        if (links.isEmpty() || y < 0f || y > totalHeight) return null
        val index = findFirst(y)
        val block = blocks[index]
        if (y < tops[index] || y > tops[index] + block.height) return null
        val offset = charOffsetAt(x, y)
        return links.firstOrNull { it.contains(offset) }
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
