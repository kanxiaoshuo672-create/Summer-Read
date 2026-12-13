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
}
