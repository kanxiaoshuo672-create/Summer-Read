package com.dsh.watchreader

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextGeometricTransform

/** 把解析器的 Android span 转成 Compose 文本，并保留连续标点挤压。 */
object Typo {
    private const val NO_START = "，。！？、；：”’）》】）〕〉」』〗〙〛…％‰℃,.!?;:%)]}"
    private const val NO_END = "“‘（《【〔〈「『〖〘〚([{ "

    fun of(source: CharSequence, compress: Boolean = true): AnnotatedString {
        val raw = source.toString()
        return buildAnnotatedString {
            append(raw)
            if (source is Spanned) {
                for (span in source.getSpans(0, source.length, StyleSpan::class.java)) {
                    val start = source.getSpanStart(span).coerceIn(0, raw.length)
                    val end = source.getSpanEnd(span).coerceIn(0, raw.length)
                    if (start >= end) continue
                    val bold = span.style and Typeface.BOLD != 0
                    val italic = span.style and Typeface.ITALIC != 0
                    if (bold || italic) {
                        addStyle(
                            SpanStyle(
                                fontWeight = if (bold) FontWeight.Bold else null,
                                fontStyle = if (italic) FontStyle.Italic else null,
                            ),
                            start,
                            end,
                        )
                    }
                }
            }
            if (!compress) return@buildAnnotatedString
            var i = 0
            while (i < raw.length) {
                val code = Character.codePointAt(raw, i)
                val next = i + Character.charCount(code)
                if (code > 127 && next < raw.length) {
                    val following = Character.codePointAt(raw, next)
                    if (following > 127 && isBoundary(code) && isBoundary(following)) {
                        addStyle(SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 0.8f)), i, next)
                    }
                }
                i = next
            }
        }
    }

    private fun isBoundary(code: Int): Boolean =
        NO_START.indexOf(code.toChar()) >= 0 || NO_END.indexOf(code.toChar()) >= 0
}
