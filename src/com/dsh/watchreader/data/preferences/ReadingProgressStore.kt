package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.data.Limits
import android.content.SharedPreferences

/**
 * 单本书阅读位置的唯一读写入口。
 *
 * [save] 在一次 Editor 中写章节、偏移、百分比、标题和时间，避免备份读到
 * “章节已更新、百分比还是旧的”这种半写状态；高频滚动路径用 apply，生命周期
 * 节点用 commit。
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

    /**
     * @param durable true 时同步 commit（生命周期节点、切章、退出阅读器）；
     *   false 时用 apply（滚动/表冠等高频路径），键仍然一次写入，不会半写。
     */
    fun save(
        book: String,
        chapter: Int,
        offset: Int,
        percent: Int,
        title: String?,
        nowMs: Long = System.currentTimeMillis(),
        durable: Boolean = true,
    ): Boolean {
        if (!durable) {
            access.apply { editor ->
                write(editor, book, chapter, offset, percent, title, nowMs)
            }
            return true
        }
        return access.transaction { _, editor ->
            write(editor, book, chapter, offset, percent, title, nowMs)
        }
    }

    private fun write(
        editor: SharedPreferences.Editor,
        book: String,
        chapter: Int,
        offset: Int,
        percent: Int,
        title: String?,
        nowMs: Long,
    ) {
        editor.putInt(ReadingPreferenceKeys.CHAPTER_PREFIX + book, chapter)
        editor.putInt(ReadingPreferenceKeys.OFFSET_PREFIX + book, offset.coerceAtLeast(0))
        editor.putInt(ReadingPreferenceKeys.PERCENT_PREFIX + book, percent.coerceIn(0, 100))
        editor.putLong(ReadingPreferenceKeys.LAST_READ_PREFIX + book, nowMs)
        if (title != null) editor.putString(ReadingPreferenceKeys.TITLE_PREFIX + book, title)
    }

    /**
     * 删除一本书的全部位置键；用于书籍删除后避免重新导入同名文件继承旧进度。
     * 只清阅读位置，不碰书签、时长、置顶、合集和设置。
     */
    fun clear(book: String): Boolean = access.transaction { _, editor ->
        editor.remove(ReadingPreferenceKeys.CHAPTER_PREFIX + book)
        editor.remove(ReadingPreferenceKeys.OFFSET_PREFIX + book)
        editor.remove(ReadingPreferenceKeys.PERCENT_PREFIX + book)
        editor.remove(ReadingPreferenceKeys.TITLE_PREFIX + book)
        editor.remove(ReadingPreferenceKeys.LAST_READ_PREFIX + book)
        editor.remove(ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX + book)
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

    /**
     * 备份恢复：整体替换阅读位置、最近书籍、会话标记和旧版待匹配进度。
     * 只清理进度相关键，绝不碰 `sec:` / `d:` / `bm:` / 设置键。
     */
    fun replaceAll(
        progresses: Map<String, Progress>,
        lastBook: String?,
        readingActive: Boolean,
        pendingRaw: String?,
    ): Boolean = access.transaction { prefs, editor ->
        for (key in prefs.all.keys) {
            if (key.startsWith(ReadingPreferenceKeys.CHAPTER_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.OFFSET_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.PERCENT_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.TITLE_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.LAST_READ_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX) ||
                key == ReadingPreferenceKeys.LAST_BOOK ||
                key == ReadingPreferenceKeys.READING_ACTIVE ||
                key == ReadingPreferenceKeys.READING_PENDING
            ) {
                editor.remove(key)
            }
        }
        for ((book, progress) in progresses.entries.sortedBy { it.key }) {
            if (book.isEmpty()) continue
            write(
                editor,
                book,
                progress.chapter.coerceAtLeast(0),
                progress.offset.coerceAtLeast(0),
                progress.percent.coerceIn(0, 100),
                progress.title.take(com.dsh.watchreader.data.Limits.MAX_READING_CHAPTER_TITLE),
                progress.lastRead.coerceAtLeast(0L),
            )
        }
        if (!lastBook.isNullOrBlank()) {
            editor.putString(ReadingPreferenceKeys.LAST_BOOK, lastBook)
            editor.putBoolean(ReadingPreferenceKeys.READING_ACTIVE, readingActive)
        }
        if (!pendingRaw.isNullOrBlank()) {
            editor.putString(ReadingPreferenceKeys.READING_PENDING, pendingRaw)
        }
    }
}
