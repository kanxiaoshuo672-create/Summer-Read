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
    val gaps: FloatArray = FloatArray(rows.size),
) {
    companion object {
        fun build(
            rows: List<ShelfRow>,
            rowHeight: Float,
            childHeight: Float,
            groupHeight: Float = rowHeight,
            cardGap: Float = 0f,
            groupGap: Float = cardGap,
            expandKey: String? = null,
            expandProgress: Float = 1f,
        ): ShelfLayout {
            val heights = FloatArray(rows.size)
            val gaps = FloatArray(rows.size)
            val keys = ArrayList<String>(rows.size)
            for (index in rows.indices) {
                val row = rows[index]
                val base = when {
                    row.child -> childHeight
                    row.fold -> groupHeight
                    else -> rowHeight
                }
                val progress = if (expandKey != null && row.group.key == expandKey) {
                    expandProgress.coerceIn(0f, 1f)
                } else {
                    null
                }
                val gap: Float
                val height: Float
                if (progress != null && row.child) {
                    val fullGap = if (row.isLastChild) cardGap else groupGap
                    gap = fullGap * progress
                    height = (base + fullGap) * progress
                } else if (progress != null && row.fold) {
                    gap = cardGap + (groupGap - cardGap) * progress
                    height = base + gap
                } else {
                    gap = gapFor(row, cardGap, groupGap)
                    height = base + gap
                }
                gaps[index] = gap
                heights[index] = height
                keys.add(row.key)
            }
            return ShelfLayout(rows, heights, ShelfMetrics.offsets(heights), keys, gaps)
        }

        /** 组内分卷/展开的合集头用紧凑缝隙，独立卡片和组尾保留 7dp 外缝。 */
        fun gapFor(row: ShelfRow, cardGap: Float, groupGap: Float): Float = when {
            cardGap == groupGap -> cardGap
            row.child -> if (row.isLastChild) cardGap else groupGap
            row.fold && row.childCount > 0 -> groupGap
            else -> cardGap
        }
    }
}

/** 按行列表身份缓存几何结果；尺寸变化由调用方 [clear]。 */
internal class ShelfLayoutCache {
    private var rows: List<ShelfRow>? = null
    private var rowHeight = -1f
    private var childHeight = -1f
    private var groupHeight = -1f
    private var cardGap = -1f
    private var groupGap = -1f
    private var expandKey: String? = null
    private var expandProgress = 1f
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
        cardGap: Float = 0f,
        groupGap: Float = cardGap,
        expandKey: String? = null,
        expandProgress: Float = 1f,
    ): ShelfLayout {
        val cached = current
        if (cached != null && rows === this.rows && rowHeight == this.rowHeight &&
            childHeight == this.childHeight && groupHeight == this.groupHeight &&
            cardGap == this.cardGap && groupGap == this.groupGap &&
            expandKey == this.expandKey && expandProgress == this.expandProgress
        ) {
            return cached
        }
        val started = System.nanoTime()
        val next = ShelfLayout.build(
            rows, rowHeight, childHeight, groupHeight, cardGap, groupGap,
            expandKey, expandProgress,
        )
        lastBuildMs = (System.nanoTime() - started) / 1_000_000L
        builds++
        this.rows = rows
        this.rowHeight = rowHeight
        this.childHeight = childHeight
        this.groupHeight = groupHeight
        this.cardGap = cardGap
        this.groupGap = groupGap
        this.expandKey = expandKey
        this.expandProgress = expandProgress
        current = next
        return next
    }

    /** 屏幕尺寸/行高配置变化时丢弃几何；下一次读取重新计算。 */
    fun clear() {
        rows = null
        current = null
    }
}
