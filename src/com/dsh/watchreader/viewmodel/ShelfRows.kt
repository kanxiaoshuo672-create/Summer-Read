package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.repository.ShelfBook

/**
 * 书架的一行：单本、合集头或展开后的分卷。
 *
 * [fold] 为 true 时是合集头（点开看分卷）；[child] 为 true 时是紧凑分卷行，
 * 没有置顶/删除按钮，点按直接打开、长按进书籍详情。
 */
internal data class ShelfRow(
    val key: String,
    val group: BookGroup,
    val book: ShelfBook?,
    val child: Boolean,
    val childIndex: Int = -1,
    val childCount: Int = 0,
    val isLastChild: Boolean = false,
) {
    val fold: Boolean get() = !child && group.foldable
    val pinned: Boolean get() = group.pinned
    val anchorName: String? get() = book?.name ?: group.books.firstOrNull()?.name
}

/** 把分组结果展开成书架行；展开状态只影响合集下面的分卷行。 */
internal object ShelfRows {
    fun build(groups: List<BookGroup>, expanded: Set<String>): List<ShelfRow> {
        val rows = ArrayList<ShelfRow>(groups.size)
        for (group in groups) {
            if (!group.foldable) {
                val book = group.books.first()
                rows.add(ShelfRow("b:${book.name}", group, book, child = false))
                continue
            }
            val isExpanded = group.key in expanded
            val childCount = if (isExpanded) group.books.size else 0
            rows.add(
                ShelfRow(
                    "g:${group.key}", group, null, child = false,
                    childCount = childCount,
                ),
            )
            if (isExpanded) {
                for ((childIndex, book) in group.books.withIndex()) {
                    rows.add(
                        ShelfRow(
                            "b:${book.name}", group, book, child = true,
                            childIndex = childIndex,
                            childCount = childCount,
                            isLastChild = childIndex == childCount - 1,
                        ),
                    )
                }
            }
        }
        return rows
    }

    /** 搜索时拍平：只保留匹配书籍，不折合集。 */
    fun flatten(books: List<ShelfBook>): List<ShelfRow> = books.map { book ->
        val group = BookGroup(
            key = "b:${book.name}",
            title = SeriesTitle.baseTitle(book.name),
            books = listOf(book),
            auto = false,
            manual = false,
        )
        ShelfRow("b:${book.name}", group, book, child = false)
    }

    /** 滚动锚点恢复：书名可能落在单本行、分卷行或已收起的合集行里。 */
    fun indexOf(rows: List<ShelfRow>, bookName: String?): Int {
        if (bookName == null) return -1
        return rows.indexOfFirst { row ->
            row.book?.name == bookName || row.group.books.any { it.name == bookName }
        }
    }
}
