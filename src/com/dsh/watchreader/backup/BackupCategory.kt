package com.dsh.watchreader.backup

/**
 * 全量备份的五个独立数据类别。
 *
 * [wire] 是写入 manifest / data JSON 的稳定标识，不能随意改名；[dataPath] 是
 * ZIP 内部固定路径。顺序也是 UI 和恢复事务的默认顺序。
 */
internal enum class BackupCategory(
    val wire: String,
    val dataPath: String,
    val title: String,
    val shortTitle: String,
) {
    BOOKS("BOOKS", "data/shelf.json", "书架书籍", "书架"),
    READING_STATS("READING_STATS", "data/reading_stats.json", "阅读时长记录", "时长"),
    BOOKMARKS("BOOKMARKS", "data/bookmarks.json", "书签", "书签"),
    READING_PROGRESS("READING_PROGRESS", "data/reading_progress.json", "阅读进度", "进度"),
    SETTINGS("SETTINGS", "data/settings.json", "设置偏好", "设置"),
    ;

    companion object {
        fun fromWire(raw: String?): BackupCategory? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }

        fun ordered(values: Collection<BackupCategory>): List<BackupCategory> =
            entries.filter { it in values }
    }
}

/** 一次备份/恢复实际选中的类别；空选择在 Manager 层直接拒绝。 */
internal data class BackupSelection(val categories: Set<BackupCategory>) {
    val isEmpty: Boolean get() = categories.isEmpty()
    val isFull: Boolean get() = categories.size == BackupCategory.entries.size

    fun ordered(): List<BackupCategory> = BackupCategory.ordered(categories)

    fun contains(category: BackupCategory): Boolean = category in categories

    fun plus(category: BackupCategory): BackupSelection =
        BackupSelection(categories + category)

    fun minus(category: BackupCategory): BackupSelection =
        BackupSelection(categories - category)

    fun toggle(category: BackupCategory): BackupSelection =
        if (category in categories) minus(category) else plus(category)

    companion object {
        fun all(): BackupSelection = BackupSelection(BackupCategory.entries.toSet())
        fun none(): BackupSelection = BackupSelection(emptySet())
        fun of(vararg categories: BackupCategory): BackupSelection =
            BackupSelection(categories.toSet())
        fun of(values: Collection<BackupCategory>): BackupSelection =
            BackupSelection(values.toSet())
    }
}
