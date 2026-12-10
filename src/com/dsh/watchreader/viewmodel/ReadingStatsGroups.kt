package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.SeriesTitle
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ShelfBook
import java.util.Locale

/**
 * 统计页的一行：单本书，或由手动合集/自动合并形成的合集。
 *
 * [percent] 对单本书是阅读进度；对合集是“已读卷数 / 总卷数”，这样圆屏上的
 * 胶囊和进度条仍然是一个含义一致的比例。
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
    ): List<StatsRow> {
        val byName = books.associateBy { it.name }
        val assigned = HashSet<String>()
        val rows = ArrayList<StatsRow>()

        for (collection in collections) {
            val members = collection.books.mapNotNull { byName[it] }
                .filter { assigned.add(it.name) }
                .sortedBy { it.name }
            if (members.isEmpty()) continue
            rows.add(groupRow("c:" + collection.name.lowercase(Locale.ROOT), collection.name, members, auto = false, manual = true))
        }

        val buckets = LinkedHashMap<String, MutableList<ShelfBook>>()
        val singles = ArrayList<ShelfBook>()
        for (book in books) {
            if (book.name in assigned) continue
            if (book.name in autoIgnored) {
                singles.add(book)
                continue
            }
            buckets.getOrPut(SeriesTitle.key(book.name)) { mutableListOf() }.add(book)
        }

        for ((key, members) in buckets) {
            val bases = members.mapTo(HashSet()) { SeriesTitle.baseTitle(it.name) }
            val duplicates = members.filter { book ->
                SeriesTitle.duplicateBase(book.name)?.let { it in bases } == true
            }.toSet()
            val volumes = members.filterNot { it in duplicates }
            singles.addAll(duplicates)
            val anyStripped = volumes.any { SeriesTitle.of(it.name).stripped }
            if (volumes.size > 1 && anyStripped) {
                val title = volumes.firstOrNull { SeriesTitle.of(it.name).stripped }
                    ?.let { SeriesTitle.of(it.name).title }
                    ?: key
                rows.add(groupRow("a:$key", title, volumes.sortedBy { it.name }, auto = true, manual = false))
            } else {
                singles.addAll(volumes)
            }
        }
        for (book in singles) rows.add(bookRow(book))

        return rows.sortedWith(
            compareByDescending<StatsRow> { it.seconds }.thenBy { it.title.lowercase(Locale.ROOT) },
        )
    }

    private fun bookRow(book: ShelfBook): StatsRow = StatsRow(
        key = "b:${book.name}",
        title = SeriesTitle.baseTitle(book.name),
        books = listOf(book),
        auto = false,
        manual = false,
        percent = book.progress.percent.coerceIn(0, 100),
        readCount = if (book.progress.percent > 0) 1 else 0,
    )

    private fun groupRow(
        key: String,
        title: String,
        members: List<ShelfBook>,
        auto: Boolean,
        manual: Boolean,
    ): StatsRow {
        val read = members.count { it.progress.percent > 0 }
        return StatsRow(
            key = key,
            title = title,
            books = members,
            auto = auto,
            manual = manual,
            percent = if (members.size == 1) {
                members.first().progress.percent.coerceIn(0, 100)
            } else {
                (read * 100 + members.size / 2) / members.size
            },
            readCount = read,
        )
    }
}
