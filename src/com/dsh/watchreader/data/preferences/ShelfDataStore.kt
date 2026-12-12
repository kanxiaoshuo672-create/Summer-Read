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
