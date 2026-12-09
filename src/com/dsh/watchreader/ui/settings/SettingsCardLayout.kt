package com.dsh.watchreader.ui.settings

/**
 * Pure geometry for settings cards. The view owns RectF/paint/View objects; this
 * file only decides where controls fit on a narrow round screen.
 */
internal object SettingsCardLayout {
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerY: Float get() = (top + bottom) / 2f

        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom
    }

    data class StepBounds(val minus: Bounds, val plus: Bounds, val test: Bounds?)

    fun segmentColumns(cardWidth: Float, d: Float): Int =
        if (cardWidth - 28 * d >= 2 * 64 * d + 8 * d) 2 else 1

    fun needsStackedSwitch(cardWidth: Float, d: Float, switchWidth: Float): Boolean =
        cardWidth - 28 * d - switchWidth - 10 * d < 76 * d

    fun stepBounds(left: Float, right: Float, top: Float, d: Float, withTest: Boolean): StepBounds {
        val middle = (left + right) / 2f
        return if (withTest) {
            StepBounds(
                minus = Bounds(left, top + 98 * d, middle - 3 * d, top + 140 * d),
                plus = Bounds(middle + 3 * d, top + 98 * d, right, top + 140 * d),
                test = Bounds(left, top + 58 * d, right, top + 92 * d),
            )
        } else {
            StepBounds(
                minus = Bounds(left, top + 62 * d, middle - 3 * d, top + 104 * d),
                plus = Bounds(middle + 3 * d, top + 62 * d, right, top + 104 * d),
                test = null,
            )
        }
    }

    fun modeSegments(
        left: Float,
        right: Float,
        top: Float,
        d: Float,
        count: Int,
        columns: Int,
    ): List<Bounds> {
        if (count <= 0 || columns <= 0) return emptyList()
        val gap = 6 * d
        val segmentWidth = (right - left - (columns - 1) * gap) / columns
        return List(count) { index ->
            val x = left + (index % columns) * (segmentWidth + gap)
            val y = top + (62 + (index / columns) * 48) * d
            Bounds(x, y, x + segmentWidth, y + 42 * d)
        }
    }
}
