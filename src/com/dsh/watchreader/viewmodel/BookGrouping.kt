package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ShelfBook
import java.util.Locale

/**
 * 一组书：单本、手动合集，或按文件名自动合并的同系列分卷。
 *
 * 统计页和书架共用这一份分组结果，区别只在排序和行样式。组里的 [books] 保持
 * 调用方传入的顺序（书架顺序），统计页需要固定顺序时自己再排。
 */
internal data class BookGroup(
    val key: String,
    val title: String,
    val books: List<ShelfBook>,
    val auto: Boolean,
    val manual: Boolean,
) {
    /** 只有多卷才折成一行；单卷手动合集在书架按普通书显示。 */
    val foldable: Boolean get() = books.size > 1

    /** 任一成员置顶，整组上浮；组行的「置顶」作用于整个合集。 */
    val pinned: Boolean get() = books.any { it.pinned }

    val seconds: Int get() = books.sumOf { it.seconds }

    /**
     * 只有读到 100% 才算“已读一本”。读过 1% 或刚打开都不算读完，
     * 避免合集里一本还没看完就显示“已读 1 本”。
     */
    val readCount: Int get() = books.count { it.progress.percent >= 100 }

    /**
     * 合集总进度：所有分卷进度的平均值（向下取整）。
     *
     * 不是“已读卷数 / 总卷数”的整卷跳变：只读了一半也如实显示一半，
     * 只有每本都到 100% 才会显示 100%，所以不会因为打开过一本就提前记成读完。
     */
    val percent: Int
        get() = if (books.size == 1) {
            books.first().progress.percent.coerceIn(0, 100)
        } else {
            (books.sumOf { it.progress.percent.coerceIn(0, 100) } / books.size).coerceIn(0, 100)
        }
}

/**
 * 书架与统计页共用的分组规则，纯函数。
 *
 * 手动合集优先，跨合集重复的书归第一个合集；其余按 [SeriesTitle] 的系列名自动
 * 合并，导入器产生的重复副本（`书名-1.epub`、`书名 (1).epub`、`书名（副本）.epub`）
 * 保持单本。自动合并只认两种证据：一本以上真的剥到卷号
 * （[SeriesTitle.Candidate.volume]），或者至少两本书共用同一个文件名、只是格式
 * 不同（`书.epub` + `书.txt`）。只是标签/作者后缀不同、文件名本身不一样的书
 * 不会被并成合集。
 *
 * 合集内部按卷号从小到大排（`xxxx.1.epub` → `xxxx.2.epub` → … → `xxxx.10.epub`），
 * 没有卷号的书保持书架原顺序、排在前面；书架展开、统计页和「下一本」都用这个顺序。
 * 组与组之间仍按组内第一本书在输入里的位置返回，书架可以直接照此排列。
 */
internal object BookGrouping {
    fun group(
        books: List<ShelfBook>,
        collections: List<ReadingCollection>,
        autoIgnored: Set<String>,
    ): List<BookGroup> {
        if (books.isEmpty()) return emptyList()
        val candidates = HashMap<String, SeriesTitle.Candidate>(books.size)
        for (book in books) candidates[book.name] = SeriesTitle.of(book.name)
        val order = compareBy<ShelfBook> { candidates.getValue(it.name).index ?: 0 }
        val groupOf = HashMap<String, BookGroup>(books.size)
        val usedKeys = HashSet<String>(collections.size)

        for (collection in collections) {
            val key = "c:" + collection.name.lowercase(Locale.ROOT)
            if (!usedKeys.add(key)) continue
            // 合集内按卷号排；没有卷号的书按书架顺序稳定排在前面。
            val names = collection.books.toHashSet()
            val members = books.filter { it.name in names && it.name !in groupOf }.sortedWith(order)
            if (members.isEmpty()) continue
            val group = BookGroup(key, collection.name, members, auto = false, manual = true)
            for (book in members) groupOf[book.name] = group
        }

        val buckets = LinkedHashMap<String, MutableList<ShelfBook>>()
        for (book in books) {
            if (book.name in groupOf) continue
            if (book.name in autoIgnored) continue
            buckets.getOrPut(SeriesTitle.keyOf(candidates.getValue(book.name))) { mutableListOf() }
                .add(book)
        }
        for ((key, members) in buckets) {
            if (members.size < 2) continue
            val bases = members.mapTo(HashSet(members.size)) { SeriesTitle.baseTitle(it.name) }
            val duplicates = members.filter { book ->
                SeriesTitle.duplicateBase(book.name)?.let { it in bases } == true
            }.toSet()
            val volumes = members.filterNot { it in duplicates }.sortedWith(order)
            if (volumes.size <= 1) continue
            // 两种才算自动合集：
            // 1) 名字里真的带着卷号（分卷系列）；
            // 2) 至少两本共用同一个文件名，只是扩展名/格式不同（同名书）。
            // 只有「【精校】」「(epub)」这类标签不同、文件名本身不一样的书不算，
            // 避免把同一本书的不同版本并成一个“卷”。
            val marked = volumes.firstOrNull { candidates.getValue(it.name).volume }
            val sameName = bases.size < members.size
            if (marked == null && !sameName) continue
            val title = if (marked != null) {
                candidates.getValue(marked.name).title
            } else {
                candidates.getValue(volumes.first().name).title
            }
            val group = BookGroup("a:$key", title, volumes, auto = true, manual = false)
            for (book in volumes) groupOf[book.name] = group
        }

        val result = ArrayList<BookGroup>(books.size)
        val emitted = HashSet<String>(books.size)
        for (book in books) {
            val group = groupOf[book.name] ?: BookGroup(
                key = "b:${book.name}",
                title = SeriesTitle.baseTitle(book.name),
                books = listOf(book),
                auto = false,
                manual = false,
            )
            if (emitted.add(group.key)) result.add(group)
        }
        return result
    }
}
