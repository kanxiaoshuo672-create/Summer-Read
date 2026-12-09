package com.dsh.watchreader.data.preferences

/** 书架元数据（目前是置顶）；与阅读进度分开，避免清理进度时误删书架偏好。 */
internal class ShelfDataStore(private val access: PreferenceAccess) {
    fun pinned(book: String): Boolean =
        access.read { it.getBoolean(ReadingPreferenceKeys.PINNED_PREFIX + book, false) }

    fun setPinned(book: String, pinned: Boolean) =
        access.apply { it.putBoolean(ReadingPreferenceKeys.PINNED_PREFIX + book, pinned) }
}
