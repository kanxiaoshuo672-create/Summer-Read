package com.dsh.watchreader.ui.library

import kotlin.math.min

/**
 * 书架页的纯几何：圆屏内缩、内容边界、空书架按钮区域。
 *
 * 与 LibraryLayout/ShelfMetrics 一样不持有 Canvas/RectF，host JVM 可直接断言。
 */
internal object LibraryGeometry {
    fun baseline(ascent: Float, descent: Float, centerY: Float): Float =
        centerY - (ascent + descent) / 2f

    fun roundInset(width: Int, height: Int, y: Float, padding: Float): Float {
        if (width <= 0 || height <= 0) return 0f
        val radius = minOf(width, height) / 2f
        if (radius <= 0f) return 0f
        val dy = (y - height / 2f).coerceIn(-radius, radius)
        val halfChord = kotlin.math.sqrt((radius * radius - dy * dy).coerceAtLeast(0f))
        return (width / 2f - halfChord + padding).coerceIn(0f, width / 2f)
    }

    fun contentInset(width: Int, height: Int, unit: Float): Float =
        maxOf(24 * unit, roundInset(width, height, 49 * unit, 2 * unit))

    fun bandInset(
        width: Int,
        height: Int,
        listTop: Float,
        listBottom: Float,
        top: Float,
        bottom: Float,
        unit: Float,
    ): Float {
        val clippedTop = maxOf(top, listTop)
        val clippedBottom = minOf(bottom, listBottom)
        if (clippedTop >= clippedBottom) return width / 2f
        return maxOf(
            contentInset(width, height, unit),
            roundInset(width, height, clippedTop, 2 * unit),
            roundInset(width, height, clippedBottom, 2 * unit),
        )
    }

    fun emptyStep(unit: Float, listTop: Float, listBottom: Float): Float =
        min(unit, (listBottom - listTop) / 116f)

    data class EmptyButton(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom
    }

    fun emptyButton(width: Int, listTop: Float, listBottom: Float, unit: Float): EmptyButton {
        val step = emptyStep(unit, listTop, listBottom)
        val buttonTop = listTop + 72 * step
        val halfWidth = min(56 * unit, width / 2f)
        return EmptyButton(
            left = width / 2f - halfWidth,
            top = buttonTop,
            right = width / 2f + halfWidth,
            bottom = buttonTop + 34 * step,
        )
    }
}
