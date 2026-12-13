package com.dsh.watchreader.data.preferences

/** 书架元数据（目前是置顶）；与阅读进度分开，避免清理进度时误删书架偏好。 */
internal class ShelfDataStore(private val access: PreferenceAccess) {
    fun pinned(book: String): Boolean =
        access.read { it.getBoolean(ReadingPreferenceKeys.PINNED_PREFIX + book, false) }

    fun setPinned(book: String, pinned: Boolean) =
        access.apply { it.putBoolean(ReadingPreferenceKeys.PINNED_PREFIX + book, pinned) }

    fun snapshotPinned(): Map<String, Boolean> = access.read { prefs ->
        val result = LinkedHashMap<String, Boolean>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (!key.startsWith(ReadingPreferenceKeys.PINNED_PREFIX)) continue
            val book = key.substring(ReadingPreferenceKeys.PINNED_PREFIX.length)
            if (book.isNotEmpty() && value == true) result[book] = true
        }
        result
    }

    /**
     * 只修改 [books] 的置顶状态，其余置顶键保持不变。
     *
     * 读改写发生在同一个 [PreferenceAccess.transaction] 里，因此书架“整组置顶”
     * 不会先把当前置顶集合读出来再整体覆盖，也就不会误取消别的书。返回 commit
     * 结果；false 表示持久化失败，调用方必须重新读取真实状态。
     */
    fun updatePinned(books: Collection<String>, pinned: Boolean): Boolean {
        val targets = books.asSequence().filter { it.isNotEmpty() }.distinct().toList()
        if (targets.isEmpty()) return true
        return access.transaction { _, editor ->
            for (book in targets) {
                if (pinned) {
                    editor.putBoolean(ReadingPreferenceKeys.PINNED_PREFIX + book, true)
                } else {
                    editor.remove(ReadingPreferenceKeys.PINNED_PREFIX + book)
                }
            }
        }
    }

    /** 只替换置顶键；书籍、进度、时长、书签、设置都不在事务范围内。 */
    fun replacePinned(pins: Map<String, Boolean>): Boolean = access.transaction { prefs, editor ->
        for (key in prefs.all.keys) {
            if (key.startsWith(ReadingPreferenceKeys.PINNED_PREFIX)) editor.remove(key)
        }
        for ((book, pinned) in pins.entries.sortedBy { it.key }) {
            if (book.isNotEmpty() && pinned) {
                editor.putBoolean(ReadingPreferenceKeys.PINNED_PREFIX + book, true)
            }
        }
    }
}
