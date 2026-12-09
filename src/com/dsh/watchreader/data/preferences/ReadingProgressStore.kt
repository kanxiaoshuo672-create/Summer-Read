package com.dsh.watchreader.data.preferences

/**
 * 单本书阅读位置的唯一读写入口。
 *
 * [save] 在同一次 commit 中写章节、偏移、百分比、标题和时间，避免备份读到
 * “章节已更新、百分比还是旧的”这种半写状态。
 */
internal class ReadingProgressStore(private val access: PreferenceAccess) {
    data class Progress(
        val chapter: Int,
        val offset: Int,
        val percent: Int,
        val title: String,
        val lastRead: Long,
    )

    fun read(book: String): Progress = access.read { prefs ->
        Progress(
            chapter = prefs.getInt(ReadingPreferenceKeys.CHAPTER_PREFIX + book, 0),
            offset = prefs.getInt(ReadingPreferenceKeys.OFFSET_PREFIX + book, 0),
            percent = prefs.getInt(ReadingPreferenceKeys.PERCENT_PREFIX + book, 0),
            title = prefs.getString(ReadingPreferenceKeys.TITLE_PREFIX + book, "").orEmpty(),
            lastRead = prefs.getLong(ReadingPreferenceKeys.LAST_READ_PREFIX + book, 0L),
        )
    }

    fun save(book: String, chapter: Int, offset: Int, percent: Int, title: String?, nowMs: Long = System.currentTimeMillis()): Boolean =
        access.transaction { _, editor ->
            editor.putInt(ReadingPreferenceKeys.CHAPTER_PREFIX + book, chapter)
            editor.putInt(ReadingPreferenceKeys.OFFSET_PREFIX + book, offset.coerceAtLeast(0))
            editor.putInt(ReadingPreferenceKeys.PERCENT_PREFIX + book, percent.coerceIn(0, 100))
            editor.putLong(ReadingPreferenceKeys.LAST_READ_PREFIX + book, nowMs)
            if (title != null) editor.putString(ReadingPreferenceKeys.TITLE_PREFIX + book, title)
        }

    /** 旧版只写百分比/章节标题的调用仍保留兼容。 */
    fun setPercent(book: String, percent: Int) =
        access.apply { it.putInt(ReadingPreferenceKeys.PERCENT_PREFIX + book, percent) }

    fun setLastChapterTitle(book: String, title: String?) =
        access.apply { it.putString(ReadingPreferenceKeys.TITLE_PREFIX + book, title.orEmpty()) }

    fun lastChapterTitle(book: String): String =
        access.read { it.getString(ReadingPreferenceKeys.TITLE_PREFIX + book, "").orEmpty() }

    fun lastRead(book: String): Long =
        access.read { it.getLong(ReadingPreferenceKeys.LAST_READ_PREFIX + book, 0L) }

    /** 兼容旧版的 `p:` 键，仅备份/调试入口使用，不是当前阅读位置。 */
    fun legacyOffset(book: String): Int =
        access.read { it.getInt(ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX + book, 0) }

    fun setLegacyOffset(book: String, offset: Int) =
        access.apply { it.putInt(ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX + book, offset) }
}
