package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ShelfBook

/**
 * 合集内的阅读顺序：当前书之后的第一本未读分卷。
 *
 * 顺序直接沿用 [BookGrouping] 排好的合集顺序（按卷号从小到大），因此
 * `xxxx.1.epub` → `xxxx.2.epub` → … → `xxxx.10.epub` 会依次自动续读。
 * 只在可折叠的合集（多卷手动合集 / 自动合并系列）里找下一本；单本、
 * 合集最后一卷、以及后面全部读完时返回 null。已读完的分卷直接跳过，避免
 * 打开后仍停在末尾、又触发一次“全书完”。
 */
internal object CollectionOrder {
    fun nextUnread(
        current: String,
        books: List<ShelfBook>,
        collections: List<ReadingCollection>,
        autoIgnored: Set<String>,
    ): String? {
        if (books.isEmpty()) return null
        val group = BookGrouping.group(books, collections, autoIgnored)
            .firstOrNull { it.foldable && it.books.any { book -> book.name == current } }
            ?: return null
        val index = group.books.indexOfFirst { it.name == current }
        if (index < 0) return null
        return group.books.asSequence()
            .drop(index + 1)
            .firstOrNull { it.progress.percent < 100 }
            ?.name
    }
}
