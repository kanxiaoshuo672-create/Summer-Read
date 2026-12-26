package com.dsh.watchreader.repository

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.preferences.ReadingProgressStore
import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore

/** 阅读状态仓储：进度、续读指针和累计时长的统一读取/写入。 */
internal class ReadingProgressRepository(
    private val files: BookFileAccess,
    private val progress: ReadingProgressStore,
    private val sessions: ReadingSessionStore,
    private val statistics: ReadingStatisticsStore,
) : ReadingStateStore {
    override fun resumeBook(): String? =
        sessions.resumeBook()?.takeIf { files.bookFile(it) != null }

    override fun recentBook(): String? =
        sessions.lastBook()?.takeIf { files.bookFile(it) != null }

    override fun clearResume(name: String) {
        sessions.clearResume(name)
    }

    override fun clearProgress(name: String) {
        progress.clear(name)
    }

    override fun progress(name: String): ReadingProgress {
        val value = progress.read(name)
        return ReadingProgress(value.chapter, value.offset, value.percent, value.title, value.lastRead)
    }

    override fun saveProgress(
        name: String,
        chapter: Int,
        offset: Int,
        percent: Int,
        title: String?,
        durable: Boolean,
    ): Boolean = progress.save(name, chapter, offset, percent, title, durable = durable)

    override fun bookSeconds(name: String): Int = statistics.bookSeconds(name)
}
