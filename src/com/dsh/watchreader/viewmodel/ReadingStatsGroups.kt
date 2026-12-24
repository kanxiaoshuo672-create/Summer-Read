package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ShelfBook
import java.util.Locale

/**
 * 统计页的一行：单本书，或由手动合集/自动合并形成的合集。
 *
 * [percent] 对单本书是阅读进度；对合集是各分卷进度的平均值。只有读到 100%
 * 才计入 [readCount]（已读本数），读过一点不会再被当成读完一卷。
 */
internal data class StatsRow(
    val key: String,
    val title: String,
    val books: List<ShelfBook>,
    val auto: Boolean,
    val manual: Boolean,
    val percent: Int,
    val readCount: Int,
) {
    val seconds: Int get() = books.sumOf { it.seconds }
    val isGroup: Boolean get() = manual || auto
}

/** 统计页「按书籍」的行筛选；同一时间只激活一个。 */
internal enum class StatsFilter { ALL, READING, FINISHED }

/** 把书架书籍切成统计页的合集行与单本行；纯函数，便于单元测试。 */
internal object StatsGroups {
    fun build(
        books: List<ShelfBook>,
        collections: List<ReadingCollection>,
        autoIgnored: Set<String>,
    ): List<StatsRow> = BookGrouping.group(books, collections, autoIgnored)
        .map { group ->
            StatsRow(
                key = group.key,
                title = group.title,
                // 合集内已按卷号排好（1、2、3…10），统计页直接沿用，
                // 保证分卷列表和「下一本」的顺序一致。
                books = group.books,
                auto = group.auto,
                manual = group.manual,
                percent = group.percent,
                readCount = group.readCount,
            )
        }
        .sortedWith(
            compareByDescending<StatsRow> { it.seconds }.thenBy { it.title.lowercase(Locale.ROOT) },
        )

    /**
     * 单本书是否属于 [filter]。
     *
     * 读者打开过但进度还是 0% 的书也算“在读”，因为它已经有阅读时长；
     * 只有真正到 100% 才算读完，沿用全项目一致的判断。
     */
    private fun matches(book: ShelfBook, filter: StatsFilter): Boolean {
        val percent = book.progress.percent
        return when (filter) {
            StatsFilter.ALL -> true
            StatsFilter.READING -> percent in 1..99 || (percent == 0 && book.seconds > 0)
            StatsFilter.FINISHED -> percent >= 100
        }
    }

    /**
     * 按当前筛选过滤行。
     *
     * 合集只留下匹配的分卷；一个都不剩就丢弃整行，剩下的用这些分卷重算
     * 平均进度与已读卷数。单本行就是只含一本书的合集，走同一套规则。
     */
    fun filter(rows: List<StatsRow>, filter: StatsFilter): List<StatsRow> {
        if (filter == StatsFilter.ALL) return rows
        return rows.mapNotNull { row ->
            val matched = row.books.filter { matches(it, filter) }
            if (matched.isEmpty()) return@mapNotNull null
            if (matched.size == row.books.size) row
            else row.copy(
                books = matched,
                percent = (matched.sumOf { it.progress.percent.coerceIn(0, 100) } / matched.size)
                    .coerceIn(0, 100),
                readCount = matched.count { it.progress.percent >= 100 },
            )
        }
    }

    /** 当前筛选下符合条件的书籍数量（合集按分卷计），用于胶囊文案。 */
    fun countBooks(rows: List<StatsRow>, filter: StatsFilter): Int = when (filter) {
        StatsFilter.ALL -> rows.sumOf { it.books.size }
        else -> rows.sumOf { row -> row.books.count { matches(it, filter) } }
    }
}
