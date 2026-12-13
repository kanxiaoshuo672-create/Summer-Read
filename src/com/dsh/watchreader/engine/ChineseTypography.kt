package com.dsh.watchreader.engine

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.ParagraphStyle
import android.text.style.ReplacementSpan
import android.text.style.ScaleXSpan
import kotlin.math.ceil

/** Keep punctuation groups atomic without inserting characters into saved/searchable text. */
internal object ChineseTypography {
    const val NO_START = "，。！？、；：”’）》】）〕〉」』〗〙〛…％‰℃,.!?;:%)]}"
    const val NO_END = "“‘（《【〔〈「『〖〘〚([{"

    @JvmStatic fun forbiddenStart(c: Int): Boolean = c in 0..0xffff && c.toChar() in NO_START
    @JvmStatic fun forbiddenEnd(c: Int): Boolean = c in 0..0xffff && c.toChar() in NO_END

    // Caller owns this display-only builder; original Block.text remains untouched.
    @JvmStatic @JvmOverloads fun apply(
        source: SpannableStringBuilder, paint: TextPaint?, width: Int,
        checkCancelled: (() -> Unit)? = null,
    ): CharSequence {
        // Consecutive CJK punctuation shares some of its side bearings.
        var i = 0
        var lastCheck = -1024
        while (i < source.length) {
            if (i - lastCheck >= 1024) {
                checkCancelled?.invoke()
                lastCheck = i
            }
            val c = Character.codePointAt(source, i)
            val next = i + Character.charCount(c)
            if (c > 127 && (forbiddenStart(c) || forbiddenEnd(c)) && next < source.length) {
                val n = Character.codePointAt(source, next)
                if (n > 127 && (forbiddenStart(n) || forbiddenEnd(n))) {
                    source.setSpan(ScaleXSpan(.8f), i, next, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            i = next
        }

        var start = -1
        var end = -1
        i = 0
        lastCheck = -1024
        while (i < source.length) {
            if (i - lastCheck >= 1024) {
                checkCancelled?.invoke()
                lastCheck = i
            }
            val c = Character.codePointAt(source, i)
            val next = i + Character.charCount(c)
            var a = -1
            var b = -1
            if (forbiddenStart(c) && i > 0 && source[i - 1] != '\n') {
                a = Character.offsetByCodePoints(source, i, -1)
                b = next
            }
            if (forbiddenEnd(c) && next < source.length && source[next] != '\n') {
                a = i
                b = Character.offsetByCodePoints(source, next, 1)
            }
            if (a >= 0) {
                if (start >= 0 && a < end) {
                    end = maxOf(end, b)
                } else {
                    if (start >= 0) add(source, start, end, paint, width, checkCancelled != null)
                    start = a
                    end = b
                }
            }
            i = next
        }
        if (start >= 0) add(source, start, end, paint, width, checkCancelled != null)
        return source
    }

    private fun add(text: SpannableStringBuilder, start: Int, end: Int, paint: TextPaint?, width: Int, prepareLayout: Boolean) {
        val run = SpannableStringBuilder(text.subSequence(start, end))
        // Strip paragraph indentation from the inline layout.
        for (span in run.getSpans(0, run.length, ParagraphStyle::class.java)) {
            run.removeSpan(span)
        }
        // TextLine draws the entire replacement once per MetricAffectingSpan slice.
        // Keep styles inside the nested layout and wrap independently on either side.
        for (span in text.getSpans(start, end, CharacterStyle::class.java)) {
            val a = text.getSpanStart(span)
            val b = text.getSpanEnd(span)
            if (a >= end || b <= start) continue
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            if (a < start) text.setSpan(CharacterStyle.wrap(span), a, start, flags)
            if (b > end) text.setSpan(CharacterStyle.wrap(span), end, b, flags)
        }
        val replacement = PunctuationRun(run, paint!!, width)
        if (prepareLayout) replacement.prepareLayout()
        text.setSpan(replacement, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private class PunctuationRun(source: CharSequence, paint: TextPaint, width: Int) : ReplacementSpan() {
        private var layout: StaticLayout? = null
        private val natural = maxOf(1, ceil(Layout.getDesiredWidth(source, paint).toDouble()).toInt())
        // A pathological punctuation chain still fits the available line width.
        private val advance = minOf(natural, maxOf(1, width))
        private val scale = advance / natural.toFloat()
        private var run: CharSequence? = source
        private var runPaint: TextPaint? = TextPaint(paint)

        fun prepareLayout(): StaticLayout {
            layout?.let { return it }
            val text = checkNotNull(run)
            val built = StaticLayout.Builder.obtain(text, 0, text.length, checkNotNull(runPaint), natural)
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .build()
            layout = built
            run = null
            runPaint = null
            return built
        }

        override fun getSize(p: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) p.getFontMetricsInt(fm)
            return advance
        }

        override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int,
                          bottom: Int, p: Paint) {
            val layout = prepareLayout()
            c.save()
            c.translate(x, (y - layout.getLineBaseline(0)).toFloat())
            c.scale(scale, 1f)
            layout.draw(c)
            c.restore()
        }
    }
}
