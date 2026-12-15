package com.dsh.watchreader.ui.library

import kotlin.math.max

/**
 * Pure geometry for the library chrome. Canvas/RectF allocation stays in the view;
 * these calculations can be tested on the host JVM without Android graphics stubs.
 */
internal object LibraryLayout {
    data class TabStrip(
        val left: Float,
        val right: Float,
        val top: Float,
        val height: Float,
        val gap: Float,
        val cell: Float,
        val maxScroll: Float,
        val count: Int,
    ) {
        fun x(index: Int, scroll: Float): Float = left - scroll + (cell + gap) * index
    }

    data class ActionBounds(
        val pinLeft: Float,
        val pinTop: Float,
        val pinRight: Float,
        val pinBottom: Float,
        val deleteLeft: Float,
        val deleteTop: Float,
        val deleteRight: Float,
        val deleteBottom: Float,
    )

    fun tabStrip(
        width: Int,
        d: Float,
        leftInset: Float,
        labelWidths: List<Float>,
        scroll: Float,
        top: Float = 49 * d,
        height: Float = 28 * d,
        gap: Float = 4 * d,
    ): TabStrip {
        val left = leftInset
        val right = width - left
        val available = (right - left).coerceAtLeast(0f)
        val count = labelWidths.size
        if (count == 0) return TabStrip(left, right, top, height, gap, 0f, 0f, 0)
        val minCell = labelWidths.max() + 8 * d
        return finishTabStrip(left, right, top, height, gap, available, count, minCell)
    }

    /** Canvas 绘制用的零分配版本：宽度数组由调用方复用一个 FloatArray。 */
    fun tabStrip(
        width: Int,
        d: Float,
        leftInset: Float,
        labelWidths: FloatArray,
        scroll: Float,
        top: Float = 49 * d,
        height: Float = 28 * d,
        gap: Float = 4 * d,
    ): TabStrip {
        val left = leftInset
        val right = width - left
        val available = (right - left).coerceAtLeast(0f)
        val count = labelWidths.size
        if (count == 0) return TabStrip(left, right, top, height, gap, 0f, 0f, 0)
        var widest = labelWidths[0]
        for (i in 1 until count) if (labelWidths[i] > widest) widest = labelWidths[i]
        return finishTabStrip(left, right, top, height, gap, available, count, widest + 8 * d)
    }

    private fun finishTabStrip(
        left: Float,
        right: Float,
        top: Float,
        height: Float,
        gap: Float,
        available: Float,
        count: Int,
        minCell: Float,
    ): TabStrip {
        val cell = max(minCell, (available - (count - 1) * gap) / count)
        val maxScroll = max(0f, cell * count + gap * (count - 1) - available)
        return TabStrip(left, right, top, height, gap, cell, maxScroll, count)
    }

    /**
     * Chip bounds for a book row. [insetAt] resolves the round-screen border at a
     * vertical span so the two actions never render outside the visible chord.
     */
    fun actionBounds(
        width: Int,
        d: Float,
        rowTop: Float,
        rowHeight: Float,
        textAscent: Float,
        textDescent: Float,
        deleteLabelWidth: Float,
        insetAt: (Float, Float) -> Float,
    ): ActionBounds? {
        val middle = width / 2f
        val y1 = rowTop + rowHeight - 4 * d
        val y0 = max(rowTop + 48 * d, y1 - 34 * d)
        val center = (y0 + y1) / 2f
        val baseline = center - (textAscent + textDescent) / 2f
        val left = insetAt(baseline + textAscent, baseline + textDescent)
        if (middle - 2 * d - left < deleteLabelWidth) return null
        return ActionBounds(
            pinLeft = left,
            pinTop = y0,
            pinRight = middle - 2 * d,
            pinBottom = y1,
            deleteLeft = middle + 2 * d,
            deleteTop = y0,
            deleteRight = width - left,
            deleteBottom = y1,
        )
    }
}
