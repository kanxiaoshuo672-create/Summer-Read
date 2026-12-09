package com.dsh.watchreader.ui.library

import kotlin.math.roundToInt

/**
 * 书架列表的纯几何计算。
 *
 * 绘制、手势和 ViewModel 都只通过这里换算行号与滚动范围，避免同一套
 * round-screen 边界公式散落在 Canvas 代码里。
 */
internal object ShelfMetrics {
    fun indexAt(
        y: Float,
        listTop: Float,
        listBottom: Float,
        rowHeight: Float,
        scroll: Int,
        count: Int,
    ): Int {
        if (y < listTop || y > listBottom || count <= 0) return -1
        val index = ((y - listTop + scroll) / rowHeight).toInt()
        return if (index in 0 until count) index else -1
    }

    fun maxScroll(
        count: Int,
        rowHeight: Float,
        listTop: Float,
        listBottom: Float,
        viewHeight: Int,
    ): Int {
        if (count <= 0) return 0
        val end = listTop + count * rowHeight
        val centerLast = end - rowHeight / 2f - viewHeight / 2f
        return maxOf(0, maxOf(centerLast, end - listBottom).roundToInt())
    }

    fun clamp(scroll: Int, count: Int, rowHeight: Float, listTop: Float, listBottom: Float, viewHeight: Int): Int {
        if (viewHeight <= 0 || listBottom <= listTop) return scroll.coerceAtLeast(0)
        return scroll.coerceIn(0, maxScroll(count, rowHeight, listTop, listBottom, viewHeight))
    }
}
