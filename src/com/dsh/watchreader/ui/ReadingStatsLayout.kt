package com.dsh.watchreader.ui

import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDuration
import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.viewmodel.StatsRow

/**
 * 统计页几何的唯一来源：顶部总览卡、章节标题、「按书籍」列表和分卷共用同一组
 * 尺寸，避免布局与绘制文件各自硬编码后出现遮挡。
 */
internal object ReadingStatsGeometry {
    const val CARD_TOP = 2f
    val CARD_HEIGHT = UiCard.Style.HERO.minHeight
    val SECTION_BASELINE = CARD_TOP + CARD_HEIGHT + 12f
    val ROWS_TOP = SECTION_BASELINE + 10f
    const val ROW_GAP = 3f
    val ROW_CARD_HEIGHT = UiCard.Style.REGULAR.minHeight
    val CHILD_CARD_HEIGHT = UiCard.Style.CHILD.minHeight
    const val BOTTOM_PAD = 26f
    const val CHART_PAD = 22f
    const val CHART_HEIGHT = 18f
    val DAY_LABEL_Y = CARD_HEIGHT - UiCard.Style.HERO.padV - 4f
    val CHART_BASE = DAY_LABEL_Y - 10f
    const val ARROW_HIT = 16f
    const val ARROW_OUTSET = 10f
}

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
            contentHeight = (ReadingStatsGeometry.ROWS_TOP + 1f + ReadingStatsGeometry.BOTTOM_PAD) * d
            return
        }
        val normalGap = ReadingStatsGeometry.ROW_GAP * d
        val innerGap = UiCard.Style.REGULAR.groupGap * d
        val rowCardHeight = UiCard.cardHeight(ReadingStatsGeometry.ROW_CARD_HEIGHT, d, UiCard.Style.REGULAR)
        val childCardHeight = UiCard.cardHeight(ReadingStatsGeometry.CHILD_CARD_HEIGHT, d, UiCard.Style.CHILD)
        // 顶部留 1dp，保持原统计行在「按书籍」标题下方的起始位置。
        var y = ReadingStatsGeometry.ROWS_TOP * d + d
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
        contentHeight = y + ReadingStatsGeometry.BOTTOM_PAD * d
    }
}
