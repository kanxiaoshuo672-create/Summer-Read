package com.dsh.watchreader.ui.library

import com.dsh.watchreader.viewmodel.ShelfRow

/**
 * 书架一次布局的不可变几何：行高、前缀和、行 Key。
 *
 * [ShelfLayoutCache] 只在行对象、行高或子行高变化时重建；字数缓存等只影响
 * 绘制内容的 State 更新不会重新分配这些数组。
 */
internal class ShelfLayout(
    val rows: List<ShelfRow>,
    val heights: FloatArray,
    val offsets: FloatArray,
    val keys: List<String>,
) {
    companion object {
        fun build(
            rows: List<ShelfRow>,
            rowHeight: Float,
            childHeight: Float,
            groupHeight: Float = rowHeight,
        ): ShelfLayout {
            val heights = FloatArray(rows.size)
            val keys = ArrayList<String>(rows.size)
            for (index in rows.indices) {
                val row = rows[index]
                heights[index] = when {
                    row.child -> childHeight
                    row.fold -> groupHeight
                    else -> rowHeight
                }
                keys.add(row.key)
            }
            return ShelfLayout(rows, heights, ShelfMetrics.offsets(heights), keys)
        }
    }
}

/** 按行列表身份缓存几何结果；尺寸变化由调用方 [clear]。 */
internal class ShelfLayoutCache {
    private var rows: List<ShelfRow>? = null
    private var rowHeight = -1f
    private var childHeight = -1f
    private var groupHeight = -1f
    private var current: ShelfLayout? = null

    /** 只用于调试统计；缓存命中时保持不变。 */
    var builds: Long = 0L
        private set
    var lastBuildMs: Long = 0L
        private set

    fun layout(
        rows: List<ShelfRow>,
        rowHeight: Float,
        childHeight: Float,
        groupHeight: Float = rowHeight,
    ): ShelfLayout {
        val cached = current
        if (cached != null && rows === this.rows && rowHeight == this.rowHeight &&
            childHeight == this.childHeight && groupHeight == this.groupHeight
        ) {
            return cached
        }
        val started = System.nanoTime()
        val next = ShelfLayout.build(rows, rowHeight, childHeight, groupHeight)
        lastBuildMs = (System.nanoTime() - started) / 1_000_000L
        builds++
        this.rows = rows
        this.rowHeight = rowHeight
        this.childHeight = childHeight
        this.groupHeight = groupHeight
        current = next
        return next
    }

    /** 屏幕尺寸/行高配置变化时丢弃几何；下一次读取重新计算。 */
    fun clear() {
        rows = null
        current = null
    }
}
