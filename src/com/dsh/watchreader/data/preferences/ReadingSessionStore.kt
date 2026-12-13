package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.data.Limits
import org.json.JSONArray
import org.json.JSONObject

/** 尚未确认写入统计的一次会话增量；id 用于崩溃后幂等重放。 */
internal data class PendingReadingChunk(
    val id: String,
    val book: String,
    val seconds: Int,
    val startWallMs: Long,
    /** 本段结束时的整书百分比；旧日志没有该字段时为 -1。 */
    val percent: Int = -1,
)

/**
 * 阅读会话状态：最近阅读书籍、是否处于阅读会话，以及待结算增量日志。
 *
 * 增量先写日志再结算，进程被杀后由 ReaderSessionCoordinator 重放；统计写入
 * 带幂等 id，因此“写入成功但日志未删除”不会重复累计。
 */
internal class ReadingSessionStore(private val access: PreferenceAccess) {
    fun lastBook(): String? = access.read { prefs ->
        prefs.getString(ReadingPreferenceKeys.LAST_BOOK, null)?.takeIf { it.isNotBlank() }
    }

    fun isActive(): Boolean = access.read { it.getBoolean(ReadingPreferenceKeys.READING_ACTIVE, false) }

    fun resumeBook(): String? = access.read { prefs ->
        if (!prefs.getBoolean(ReadingPreferenceKeys.READING_ACTIVE, false)) return@read null
        prefs.getString(ReadingPreferenceKeys.LAST_BOOK, null)?.takeIf { it.isNotBlank() }
    }

    /** 同时更新最近书籍和会话标记，避免应用重启后只恢复一半状态。 */
    fun start(book: String): Boolean = access.transaction { _, editor ->
        editor.putString(ReadingPreferenceKeys.LAST_BOOK, book)
        editor.putBoolean(ReadingPreferenceKeys.READING_ACTIVE, true)
    }

    fun stop(): Boolean = access.transaction { _, editor ->
        editor.putBoolean(ReadingPreferenceKeys.READING_ACTIVE, false)
    }

    fun clearResume(book: String): Boolean = access.transaction { prefs, editor ->
        if (prefs.getString(ReadingPreferenceKeys.LAST_BOOK, null) == book) {
            editor.remove(ReadingPreferenceKeys.LAST_BOOK)
            editor.putBoolean(ReadingPreferenceKeys.READING_ACTIVE, false)
        }
    }

    fun pendingChunks(): List<PendingReadingChunk> = access.read { prefs ->
        decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null))
    }

    fun appendPending(chunk: PendingReadingChunk): Boolean {
        if (chunk.seconds !in 1..MAX_CHUNK_SECONDS || chunk.id.isBlank() ||
            chunk.id.length > MAX_CHUNK_ID || chunk.book.isBlank() ||
            chunk.book.length > Limits.MAX_READING_BOOK_NAME ||
            chunk.startWallMs < 0L || chunk.percent !in -1..100
        ) {
            return false
        }
        return access.transaction { prefs, editor ->
            val chunks = decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null))
                .filterNot { it.id == chunk.id }
                .toMutableList()
            chunks.add(chunk)
            // 正常只会有一条；上限用于防止长期写盘失败时无界增长。
            while (chunks.size > MAX_PENDING) chunks.removeAt(0)
            editor.putString(ReadingPreferenceKeys.PENDING_CHUNKS, encodePending(chunks))
        }
    }

    fun removePending(id: String): Boolean = access.transaction { prefs, editor ->
        val chunks = decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null))
            .filterNot { it.id == id }
        if (chunks.isEmpty()) editor.remove(ReadingPreferenceKeys.PENDING_CHUNKS)
        else editor.putString(ReadingPreferenceKeys.PENDING_CHUNKS, encodePending(chunks))
    }

    /** 全量恢复统计/进度前清空结算日志，避免旧日志在恢复后再次累计到新数据。 */
    fun clearJournal(): Boolean = access.transaction { _, editor ->
        editor.remove(ReadingPreferenceKeys.PENDING_CHUNKS)
        editor.remove(ReadingPreferenceKeys.APPLIED_CHUNKS)
    }

    private fun encodePending(chunks: List<PendingReadingChunk>): String {
        val array = JSONArray()
        for (chunk in chunks) {
            array.put(
                JSONObject()
                    .put("id", chunk.id)
                    .put("book", chunk.book)
                    .put("seconds", chunk.seconds)
                    .put("start", chunk.startWallMs)
                    .put("pct", chunk.percent),
            )
        }
        return array.toString()
    }

    private fun decodePending(raw: String?): List<PendingReadingChunk> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id", "")
                    .takeIf { it.isNotBlank() && it.length <= MAX_CHUNK_ID } ?: return@mapNotNull null
                val book = item.optString("book", "")
                    .takeIf { it.isNotBlank() && it.length <= Limits.MAX_READING_BOOK_NAME }
                    ?: return@mapNotNull null
                val seconds = item.optInt("seconds", 0)
                    .takeIf { it in 1..MAX_CHUNK_SECONDS } ?: return@mapNotNull null
                val start = item.optLong("start", 0L).takeIf { it >= 0L } ?: return@mapNotNull null
                val percent = item.optInt("pct", -1).takeIf { it in -1..100 } ?: return@mapNotNull null
                PendingReadingChunk(id, book, seconds, start, percent)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private companion object {
        const val MAX_PENDING = 32
        const val MAX_CHUNK_ID = 128

        /** 正常每 60 秒 checkpoint 一次；单条日志超过一天只可能是损坏/伪造数据。 */
        const val MAX_CHUNK_SECONDS = 24 * 60 * 60
    }
}
