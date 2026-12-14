package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.repository.ShelfBook

/**
 * 书架显示顺序：置顶优先，其余按持久化的书架次序；尚未写入次序的新书保持扫描顺序。
 *
 * 书架页和合集内续读必须共用这一份排序。此前续读直接拿目录扫描顺序分组，
 * 手动合集/同名合集没有卷号时会按目录顺序而不是用户看到的书架顺序找下一本。
 */
internal fun orderShelfBooks(books: List<ShelfBook>, shelfOrder: List<String>): List<ShelfBook> {
    val ranks = shelfOrder.withIndex().associate { (rank, name) -> name to rank }
    return books.sortedWith(
        compareByDescending<ShelfBook> { it.pinned }
            .thenBy { ranks[it.name] ?: Int.MAX_VALUE },
    )
}
