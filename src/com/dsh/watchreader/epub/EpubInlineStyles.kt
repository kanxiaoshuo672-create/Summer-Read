package com.dsh.watchreader.epub

import android.graphics.Typeface
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import java.util.Locale

internal object EpubFontScale {
    fun relative(child: String?, owner: String?): Float {
        val childValue = value(child) ?: return 1f
        val ownerValue = value(owner) ?: value("1em") ?: return 1f
        // A relative size cannot be compared with an absolute size without the
        // layout's base text size; keep those combinations at 1 instead of guessing.
        if (childValue.unit != ownerValue.unit) return 1f
        val scale = childValue.value / ownerValue.value
        return if (scale.isFinite()) scale.coerceIn(.6f, 1.8f) else 1f
    }

    private enum class Unit { RELATIVE, PX }

    private class Value(val value: Float, val unit: Unit)

    private fun value(raw: String?): Value? {
        val text = raw?.trim { it <= ' ' }?.lowercase(Locale.US) ?: return null
        return when (text) {
            "xx-small" -> Value(.6f, Unit.RELATIVE)
            "x-small" -> Value(.7f, Unit.RELATIVE)
            "small" -> Value(.85f, Unit.RELATIVE)
            "medium", "initial", "inherit", "unset" -> Value(1f, Unit.RELATIVE)
            "large" -> Value(1.15f, Unit.RELATIVE)
            "x-large" -> Value(1.3f, Unit.RELATIVE)
            "xx-large" -> Value(1.5f, Unit.RELATIVE)
            "smaller" -> Value(.85f, Unit.RELATIVE)
            "larger" -> Value(1.2f, Unit.RELATIVE)
            else -> when {
                text.endsWith("rem") -> number(text.dropLast(3))?.let { Value(it, Unit.RELATIVE) }
                text.endsWith("em") -> number(text.dropLast(2))?.let { Value(it, Unit.RELATIVE) }
                text.endsWith("%") -> number(text.dropLast(1))?.let { Value(it / 100f, Unit.RELATIVE) }
                text.endsWith("px") -> number(text.dropLast(2))?.let { Value(it, Unit.PX) }
                text.endsWith("pt") -> number(text.dropLast(2))?.let { Value(it * 4f / 3f, Unit.PX) }
                else -> null
            }
        }
    }

    private fun number(text: String): Float? = try {
        text.toFloat()
    } catch (_: Exception) {
        null
    }
}

internal enum class InlineSpanKind {
    BOLD_ITALIC,
    UNDERLINE,
    RELATIVE_SIZE,
    FONT_FAMILY,
    VERTICAL_ALIGN,
}

internal data class InlineSpanRange(
    val kind: InlineSpanKind,
    val start: Int,
    val end: Int,
    val style: Int = 0,
    val scale: Float = 1f,
    val value: String? = null,
)

/** Marker span carrying a CSS family until ReaderChapterLayout resolves a Typeface. */
internal class EpubFontFamilySpan(
    val family: String,
    private val resolved: Typeface? = null,
) : MetricAffectingSpan() {
    private fun apply(paint: TextPaint) {
        val typeface = resolved ?: return
        paint.typeface = Typeface.create(typeface, paint.typeface?.style ?: Typeface.NORMAL)
    }

    override fun updateDrawState(paint: TextPaint) = apply(paint)

    override fun updateMeasureState(paint: TextPaint) = apply(paint)
}

/**
 * Decides span ranges for one paragraph without touching Android text classes.
 * Same-style adjacent text stays in one range; attributes evolve independently.
 */
internal class InlineStyleTracker(private val emit: (InlineSpanRange) -> Unit) {
    private var styleStart = 0
    private var spanStyle = -1
    private var underlineStart = -1
    private var scaleStart = -1
    private var spanScale = 1f
    private var familyStart = -1
    private var spanFamily: String? = null
    private var verticalStart = -1
    private var spanVertical: String? = null

    fun reset() {
        styleStart = 0
        spanStyle = -1
        underlineStart = -1
        scaleStart = -1
        spanScale = 1f
        familyStart = -1
        spanFamily = null
        verticalStart = -1
        spanVertical = null
    }

    fun append(
        offset: Int,
        exactStyle: Int,
        underlined: Boolean,
        fontScale: Float,
        fontFamily: String? = null,
        verticalAlign: String? = null,
    ) {
        if (spanStyle == -1) {
            spanStyle = exactStyle
            styleStart = offset
        } else if (exactStyle != spanStyle) {
            closeStyle(offset)
            spanStyle = exactStyle
            styleStart = offset
        }
        if (underlined) {
            if (underlineStart < 0) underlineStart = offset
        } else if (underlineStart >= 0) {
            if (underlineStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.UNDERLINE, underlineStart, offset))
            }
            underlineStart = -1
        }
        if (fontScale != 1f) {
            if (scaleStart < 0) {
                scaleStart = offset
                spanScale = fontScale
            } else if (fontScale != spanScale) {
                if (scaleStart < offset) {
                    emit(InlineSpanRange(InlineSpanKind.RELATIVE_SIZE, scaleStart, offset, scale = spanScale))
                }
                scaleStart = offset
                spanScale = fontScale
            }
        } else if (scaleStart >= 0) {
            if (scaleStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.RELATIVE_SIZE, scaleStart, offset, scale = spanScale))
            }
            scaleStart = -1
            spanScale = 1f
        }
        if (fontFamily != null) {
            if (familyStart < 0) {
                familyStart = offset
                spanFamily = fontFamily
            } else if (fontFamily != spanFamily) {
                if (familyStart < offset) {
                    emit(InlineSpanRange(InlineSpanKind.FONT_FAMILY, familyStart, offset, value = spanFamily))
                }
                familyStart = offset
                spanFamily = fontFamily
            }
        } else if (familyStart >= 0) {
            if (familyStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.FONT_FAMILY, familyStart, offset, value = spanFamily))
            }
            familyStart = -1
            spanFamily = null
        }
        if (verticalAlign != null) {
            if (verticalStart < 0) {
                verticalStart = offset
                spanVertical = verticalAlign
            } else if (verticalAlign != spanVertical) {
                if (verticalStart < offset) {
                    emit(InlineSpanRange(InlineSpanKind.VERTICAL_ALIGN, verticalStart, offset, value = spanVertical))
                }
                verticalStart = offset
                spanVertical = verticalAlign
            }
        } else if (verticalStart >= 0) {
            if (verticalStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.VERTICAL_ALIGN, verticalStart, offset, value = spanVertical))
            }
            verticalStart = -1
            spanVertical = null
        }
    }

    fun finish(offset: Int) {
        if (spanStyle != -1) closeStyle(offset)
        if (underlineStart >= 0 && underlineStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.UNDERLINE, underlineStart, offset))
        }
        if (scaleStart >= 0 && scaleStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.RELATIVE_SIZE, scaleStart, offset, scale = spanScale))
        }
        if (familyStart >= 0 && familyStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.FONT_FAMILY, familyStart, offset, value = spanFamily))
        }
        if (verticalStart >= 0 && verticalStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.VERTICAL_ALIGN, verticalStart, offset, value = spanVertical))
        }
        reset()
    }

    private fun closeStyle(end: Int) {
        if (styleStart < end) {
            emit(InlineSpanRange(InlineSpanKind.BOLD_ITALIC, styleStart, end, style = spanStyle))
        }
    }
}
