package com.dsh.watchreader.ui.library


import kotlin.math.roundToInt
/**
 * 书架列表的纯几何计算。
 *
 * 行高不再统一（合集头 98dp、分卷 54dp），所以调用方先给每行高度，由这里生成
 * 前缀和；命中、滚动范围都基于同一份 [offsets]，绘制和手势不会各算一套。
 */
internal object ShelfMetrics {
    /** 每行高度的前缀和；`offsets.size = heights.size + 1`，`offsets[0] = 0`。 */
    fun offsets(heights: FloatArray): FloatArray {
        val result = FloatArray(heights.size + 1)
        for (index in heights.indices) {
            result[index + 1] = result[index] + heights[index].coerceAtLeast(0f)
        }
        return result
    }

    /**
     * 当前视口实际覆盖的行范围（闭区间）。
     *
     * 行 top = listTop - scroll + offsets[index]，因此换算到内容坐标后只需找：
     * - 第一行满足 `offsets[index + 1] > scroll`；
     * - 最后一行满足 `offsets[index] < scroll + (listBottom - listTop)`。
     *
     * 两次二分，避免绘制时从第 0 行扫描到 1000 行。空列表、越界滚动、零高行和
     * 恰好贴在裁剪边界上的行都返回安全的空范围。
     */
    fun visibleRange(
        offsets: FloatArray,
        scroll: Int,
        listTop: Float,
        listBottom: Float,
    ): IntRange {
        val count = offsets.size - 1
        if (count <= 0 || listBottom <= listTop) return IntRange.EMPTY
        val total = offsets[count]
        val contentTop = scroll.coerceAtLeast(0).toFloat()
        if (total <= contentTop) return IntRange.EMPTY
        val contentBottom = contentTop + (listBottom - listTop)
        val first = firstRowEndingAfter(offsets, count, contentTop)
        val lastExclusive = firstRowStartingAtOrAfter(offsets, count, contentBottom)
        if (first >= lastExclusive) return IntRange.EMPTY
        return first..(lastExclusive - 1)
    }

    private fun firstRowEndingAfter(offsets: FloatArray, count: Int, contentTop: Float): Int {
        var low = 0
        var high = count - 1
        while (low < high) {
            val middle = (low + high) ushr 1
            if (offsets[middle + 1] <= contentTop) low = middle + 1 else high = middle
        }
        return low
    }

    private fun firstRowStartingAtOrAfter(offsets: FloatArray, count: Int, contentBottom: Float): Int {
        var low = 0
        var high = count
        while (low < high) {
            val middle = (low + high) ushr 1
            if (offsets[middle] < contentBottom) low = middle + 1 else high = middle
        }
        return low
    }

    /**
     * 命中测试。`gap` 是每行槽位末尾不可点击的缝隙；传入后，缝隙里的点击返回 -1，
     * 与绘制的卡片视觉边界保持一致（不传时保持旧的连续槽位语义）。
     */
    fun indexAt(
        y: Float,
        listTop: Float,
        listBottom: Float,
        offsets: FloatArray,
        scroll: Int,
        gap: Float = 0f,
        gaps: FloatArray? = null,
    ): Int {
        if (y < listTop || y > listBottom) return -1
        val count = offsets.size - 1
        if (count <= 0) return -1
        val content = y - listTop + scroll
        if (content < 0f || content >= offsets[count]) return -1
        var low = 0
        var high = count - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            when {
                content < offsets[middle] -> high = middle - 1
                content >= offsets[middle + 1] -> low = middle + 1
                content - offsets[middle] >=
                    offsets[middle + 1] - offsets[middle] - (gaps?.getOrNull(middle) ?: gap) -> return -1
                else -> return middle
            }
        }
        return -1
    }

    fun maxScroll(
        offsets: FloatArray,
        listTop: Float,
        listBottom: Float,
        viewHeight: Int,
    ): Int {
        val count = offsets.size - 1
        if (count <= 0) return 0
        val end = listTop + offsets[count]
        val lastHeight = offsets[count] - offsets[count - 1]
        val centerLast = end - lastHeight / 2f - viewHeight / 2f
        return maxOf(0, maxOf(centerLast, end - listBottom).roundToInt())
    }

    fun clamp(
        scroll: Int,
        offsets: FloatArray,
        listTop: Float,
        listBottom: Float,
        viewHeight: Int,
    ): Int {
        if (viewHeight <= 0 || listBottom <= listTop) return scroll.coerceAtLeast(0)
        return scroll.coerceIn(0, maxScroll(offsets, listTop, listBottom, viewHeight))
    }
}
