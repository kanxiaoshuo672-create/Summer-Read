package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.repository.ShelfBook
import java.text.Collator
import java.util.Locale

/**
 * 书架排序方式。只决定「置顶书之外」的顺序；置顶书始终排在最前面。
 *
 * 顺序与设置页点击循环一致：RECENT -> PROGRESS -> DURATION -> TITLE -> RECENT。
 */
internal enum class ShelfSortMode(val label: String) {
    RECENT("最近阅读优先"),
    PROGRESS("阅读进度优先"),
    DURATION("阅读时长优先"),
    TITLE("书名排序");

    fun next(): ShelfSortMode = values()[(ordinal + 1) % values().size]

    companion object {
        fun fromOrdinal(value: Int): ShelfSortMode = values().getOrElse(value) { RECENT }
    }
}

/**
 * 书架显示顺序：置顶优先，其余按排序模式；未启用排序时只按持久化的书架次序。
 *
 * [mode] 为 null 表示设置里的「书架排序方式」开关关闭，此时保持默认顺序；
 * 旧调用只传 [recentBook] 时仍按「最近阅读优先」展示，兼容 9.6.0 及更早行为。
 * 合集内「下一本」续读不传排序参数，避免打乱系列卷号顺序。
 *
 * Collator 不是线程安全对象；每次比较从 ThreadLocal 取一份，后台书架刷新与
 * 设置页读取也不会共享实例。
 */
internal fun orderShelfBooks(
    books: List<ShelfBook>,
    shelfOrder: List<String>,
    recentBook: String? = null,
    mode: ShelfSortMode? = if (recentBook != null) ShelfSortMode.RECENT else null,
): List<ShelfBook> {
    if (mode == null) {
        val ranks = shelfOrder.withIndex().associate { (rank, name) -> name to rank }
        return books.sortedWith(compareByDescending<ShelfBook> { it.pinned }.thenBy { ranks[it.name] ?: Int.MAX_VALUE })
    }
    val ranks = shelfOrder.withIndex().associate { (rank, name) -> name to rank }
    fun rank(book: ShelfBook): Int = ranks[book.name] ?: Int.MAX_VALUE
    return when (mode) {
        ShelfSortMode.RECENT -> books.sortedWith(
            compareByDescending<ShelfBook> { it.pinned }
                .thenByDescending { recentBook != null && !it.pinned && it.name == recentBook }
                .thenBy { rank(it) },
        )
        ShelfSortMode.PROGRESS -> books.sortedWith(
            compareByDescending<ShelfBook> { it.pinned }
                .thenByDescending { it.progress.percent }
                .thenBy { rank(it) },
        )
        ShelfSortMode.DURATION -> books.sortedWith(
            compareByDescending<ShelfBook> { it.pinned }
                .thenByDescending { it.seconds }
                .thenBy { rank(it) },
        )
        ShelfSortMode.TITLE -> books.sortedWith(
            Comparator<ShelfBook> { a, b ->
                when {
                    a.pinned != b.pinned -> if (a.pinned) -1 else 1
                    else -> {
                        val title = CN_COLLATOR.get()!!.compare(
                            SeriesTitle.baseTitle(a.name),
                            SeriesTitle.baseTitle(b.name),
                        )
                        if (title != 0) title else rank(a).compareTo(rank(b))
                    }
                }
            },
        )
    }
}

private val CN_COLLATOR: ThreadLocal<Collator> = ThreadLocal.withInitial {
    Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY }
}
