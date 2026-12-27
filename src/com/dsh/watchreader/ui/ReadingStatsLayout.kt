package com.dsh.watchreader.ui

import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDuration
import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.viewmodel.StatsRow

/** 统计页的一行：单本/合集头，或展开后的分卷。top/height 在动画中原地更新。 */
internal data class StatsEntry(
    val row: StatsRow,
    val child: ShelfBook?,
    var top: Float,
    var height: Float,
    val first: Boolean,
    val last: Boolean,
    val childTitle: String? = null,
    val childDuration: String? = null,
    val childInfo: String? = null,
    val rowProgress: String? = null,
    val rowMeta: String? = null,
)

/**
 * 统计页列表几何与文案缓存。仅在行集合、展开集合、宽度或尺寸单位变化时重建
 * Entry；展开/收起动画帧只原地写 top/height，不分配列表或字符串。
 */
internal class ReadingStatsLayout {
    private var rows: List<StatsRow>? = null
    private var expanded: Set<String>? = null
    private var width = -1
    private var unit = Float.NaN
    private var initialized = false
    private var expandKey: String? = null
    private var expandProgress = 1f

    var entries: List<StatsEntry> = emptyList()
        private set
    var contentHeight = 0f
        private set

    fun prepare(
        rows: List<StatsRow>,
        expanded: Set<String>,
        width: Int,
        d: Float,
        expandKey: String?,
        expandProgress: Float,
    ) {
        this.expandKey = expandKey
        this.expandProgress = expandProgress
        if (initialized && rows === this.rows && expanded === this.expanded &&
            width == this.width && unit == d
        ) {
            return
        }
        this.rows = rows
        this.expanded = expanded
        this.width = width
        this.unit = d
        initialized = true
        val list = ArrayList<StatsEntry>(rows.size)
        for (row in rows) {
            val isExpanded = row.isGroup && row.key in expanded
            val progress = if (row.percent > 0) "${row.percent}%" else "未读"
            val meta = if (row.isGroup) {
                val suffix = when {
                    row.manual && row.auto -> "合集 · 自动"
                    row.manual -> "合集"
                    else -> "自动合并"
                }
                "${ReadingDuration.duration(row.seconds)} · ${row.books.size} 卷 · 已读 ${row.readCount} 本 · $suffix"
            } else {
                ReadingDuration.duration(row.seconds)
            }
            if (isExpanded) {
                list.add(
                    StatsEntry(
                        row, null, 0f, 0f, first = true, last = false,
                        rowProgress = progress, rowMeta = meta,
                    ),
                )
                for ((index, book) in row.books.withIndex()) {
                    val last = index == row.books.lastIndex
                    val duration = ReadingDuration.duration(book.seconds)
                    val percent = book.progress.percent.coerceIn(0, 100)
                    list.add(
                        StatsEntry(
                            row, book, 0f, 0f, first = false, last = last,
                            childTitle = SeriesTitle.baseTitle(book.name),
                            childDuration = duration,
                            childInfo = "$percent% · $duration",
                        ),
                    )
                }
            } else {
                list.add(
                    StatsEntry(
                        row, null, 0f, 0f, first = true, last = true,
                        rowProgress = progress, rowMeta = meta,
                    ),
                )
            }
        }
        entries = list
        updateExpand(expandKey, expandProgress)
    }

    /** 展开动画帧原地写 top/height 与总高度，不重建 Entry 列表。 */
    fun updateExpand(expandKey: String?, expandProgress: Float) {
        this.expandKey = expandKey
        this.expandProgress = expandProgress
        val sourceRows = rows ?: return
        val sourceExpanded = expanded ?: return
        if (width <= 0) return
        val d = unit
        if (entries.isEmpty()) {
            contentHeight = (ROWS_TOP + 1f + BOTTOM_PAD) * d
            return
        }
        val normalGap = ROW_GAP * d
        val innerGap = Ui.CARD_GROUP_GAP * d
        val rowCardHeight = ROW_CARD_HEIGHT * d
        val childCardHeight = CHILD_CARD_HEIGHT * d
        // 顶部留 1dp，保持原统计行在「按书籍」标题下方的起始位置。
        var y = ROWS_TOP * d + d
        var entryIndex = 0
        for (row in sourceRows) {
            val isExpanded = row.isGroup && row.key in sourceExpanded
            val animating = row.key == expandKey
            val t = if (animating) expandProgress.coerceIn(0f, 1f) else 1f
            if (entryIndex >= entries.size) break
            val header = entries[entryIndex++]
            header.top = y
            header.height = rowCardHeight
            if (!isExpanded) {
                y += rowCardHeight + normalGap
                continue
            }
            val headerGap = if (animating) M3eMotion.lerp(normalGap, innerGap, t) else innerGap
            y += rowCardHeight + headerGap
            for (index in row.books.indices) {
                if (entryIndex >= entries.size) break
                val last = index == row.books.lastIndex
                val fullGap = if (last) normalGap else innerGap
                val childHeight = if (animating) childCardHeight * t else childCardHeight
                val childGap = if (animating) fullGap * t else fullGap
                val child = entries[entryIndex++]
                child.top = y
                child.height = childHeight
                y += childHeight + childGap
            }
        }
        contentHeight = y + BOTTOM_PAD * d
    }

    private companion object {
        const val ROWS_TOP = 134f
        const val ROW_GAP = 3f
        const val ROW_CARD_HEIGHT = 41f
        const val CHILD_CARD_HEIGHT = 29f
        const val BOTTOM_PAD = 26f
    }
}
