package com.dsh.watchreader.data.preferences

/**
 * 书架一行需要的阅读元数据（置顶、进度、单书时长）。
 *
 * 这些键分散在 reader 文件的多个前缀下。书架一次要读几百本，逐本调用
 * [ShelfDataStore.pinned]、[ReadingProgressStore.read] 和
 * [ReadingStatisticsStore.bookSeconds] 会重复获取同一把文件锁；这里在**一次**
 * 读锁内按书名批量读取，返回不可变快照供 Repository 组装。
 *
 * 不新增第二份持久化数据，也不缓存读数；每次 refresh 都读取当前值。
 */
internal data class ShelfMetadataSnapshot(
    val pinned: Set<String>,
    val progress: Map<String, ReadingProgressStore.Progress>,
    val seconds: Map<String, Int>,
)

internal class ShelfMetadataStore(
    private val access: PreferenceAccess,
    private val identities: BookIdentityStore = BookIdentityStore(access),
) {
    fun read(books: Collection<String>): ShelfMetadataSnapshot = access.read { prefs ->
        val pinned = LinkedHashSet<String>()
        val progress = HashMap<String, ReadingProgressStore.Progress>(books.size)
        val seconds = HashMap<String, Int>(books.size)
        for (book in books) {
            if (prefs.getBoolean(ReadingPreferenceKeys.PINNED_PREFIX + book, false)) {
                pinned.add(book)
            }
            val chapter = prefs.getInt(ReadingPreferenceKeys.CHAPTER_PREFIX + book, 0)
            val offset = prefs.getInt(ReadingPreferenceKeys.OFFSET_PREFIX + book, 0)
            val percent = prefs.getInt(ReadingPreferenceKeys.PERCENT_PREFIX + book, 0)
            val title = prefs.getString(ReadingPreferenceKeys.TITLE_PREFIX + book, "").orEmpty()
            val lastRead = prefs.getLong(ReadingPreferenceKeys.LAST_READ_PREFIX + book, 0L)
            if (chapter != 0 || offset != 0 || percent != 0 || title.isNotEmpty() || lastRead != 0L) {
                progress[book] = ReadingProgressStore.Progress(chapter, offset, percent, title, lastRead)
            }
            val id = identities.idOf(book)
            val newKey = id?.let { ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + it }
            val bookSeconds = if (newKey != null && prefs.contains(newKey)) {
                prefs.getInt(newKey, 0)
            } else {
                prefs.getInt(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + book, 0)
            }
            if (bookSeconds != 0) seconds[book] = bookSeconds
        }
        ShelfMetadataSnapshot(pinned, progress, seconds)
    }
}
