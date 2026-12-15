package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.data.Limits
import org.json.JSONArray
import org.json.JSONObject

/** 待结算日志的持久化状态。PROCESSING 在进程终止后会被当作可重试记录恢复。 */
internal enum class PendingChunkState {
    PENDING,
    PROCESSING,
    COMMITTED,
}

/** 尚未确认写入统计的一次会话增量；id 用于崩溃后幂等重放。 */
internal data class PendingReadingChunk(
    val id: String,
    val book: String,
    val seconds: Int,
    val startWallMs: Long,
    /** 本段结束时的整书百分比；旧日志没有该字段时为 -1。 */
    val percent: Int = -1,
    /** 稳定书籍身份；旧日志没有该字段时由 book（文件名）解析。 */
    val bookId: String = "",
    /** 本段新增的阅读进度百分点；旧日志为 -1，按 ending-last 兼容计算。 */
    val progressDelta: Int = -1,
    val state: PendingChunkState = PendingChunkState.PENDING,
)

/**
 * 阅读会话状态：最近阅读书籍、是否处于阅读会话，以及待结算增量日志。
 *
 * 增量先写日志再结算，进程被杀后由 ReaderSessionCoordinator 重放；统计写入
 * 带幂等 id，因此“写入成功但日志未删除”不会重复累计。日志达到保护阈值后
 * 只置位容量保护状态，绝不删除任何未结算记录。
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
        decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null)).chunks
    }

    fun pendingCount(): Int = pendingChunks().size

    /** 数量达到保护阈值时保持 true；成功结算清理后自动回落。 */
    fun protectionActive(): Boolean = access.read { prefs ->
        prefs.getBoolean(ReadingPreferenceKeys.PENDING_PROTECTION, false) ||
            decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null)).chunks.size >=
            PENDING_PROTECTION_THRESHOLD
    }

    fun appendPending(chunk: PendingReadingChunk): Boolean {
        if (!valid(chunk)) return false
        return access.transaction { prefs, editor ->
            val decoded = decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null))
            if (decoded.corrupt && !prefs.contains(ReadingPreferenceKeys.PENDING_CORRUPT)) {
                editor.putString(ReadingPreferenceKeys.PENDING_CORRUPT, decoded.raw.orEmpty())
            }
            val chunks = decoded.chunks.filterNot { it.id == chunk.id }.toMutableList()
            chunks.add(chunk)
            editor.putString(ReadingPreferenceKeys.PENDING_CHUNKS, encodePending(chunks))
            editor.putBoolean(
                ReadingPreferenceKeys.PENDING_PROTECTION,
                chunks.size >= PENDING_PROTECTION_THRESHOLD,
            )
        }
    }

    /** 结算开始：先持久化 PROCESSING；即使此后进程被杀，恢复流程仍会重试该记录。 */
    fun markProcessing(id: String): Boolean = updateState(id, PendingChunkState.PROCESSING)

    /** 统计事务已确认后再标记 COMMITTED；清理日志失败时可据此安全重试删除。 */
    fun markCommitted(id: String): Boolean = updateState(id, PendingChunkState.COMMITTED)

    /** 统计事务失败时退回 PENDING，后续 checkpoint/启动恢复可以继续处理。 */
    fun markPending(id: String): Boolean = updateState(id, PendingChunkState.PENDING)

    fun removePending(id: String): Boolean = access.transaction { prefs, editor ->
        val current = decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null))
        if (current.corrupt && !prefs.contains(ReadingPreferenceKeys.PENDING_CORRUPT)) {
            editor.putString(ReadingPreferenceKeys.PENDING_CORRUPT, current.raw.orEmpty())
        }
        val chunks = current.chunks.filterNot { it.id == id }
        if (chunks.isEmpty()) editor.remove(ReadingPreferenceKeys.PENDING_CHUNKS)
        else editor.putString(ReadingPreferenceKeys.PENDING_CHUNKS, encodePending(chunks))
        editor.putBoolean(
            ReadingPreferenceKeys.PENDING_PROTECTION,
            chunks.size >= PENDING_PROTECTION_THRESHOLD,
        )
    }

    /** 全量恢复统计/进度前清空结算日志，避免旧日志在恢复后再次累计到新数据。 */
    fun clearJournal(): Boolean = access.transaction { prefs, editor ->
        for (key in prefs.all.keys) {
            if (key == ReadingPreferenceKeys.PENDING_CHUNKS ||
                key == ReadingPreferenceKeys.APPLIED_CHUNKS ||
                key == ReadingPreferenceKeys.PENDING_PROTECTION ||
                key.startsWith(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX)
            ) {
                editor.remove(key)
            }
        }
    }


    /** 统计和幂等标记已提交后，在一个事务里删除日志与对应标记。 */
    fun completePending(id: String): Boolean = access.transaction { prefs, editor ->
        val current = decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null))
        if (current.corrupt && !prefs.contains(ReadingPreferenceKeys.PENDING_CORRUPT)) {
            editor.putString(ReadingPreferenceKeys.PENDING_CORRUPT, current.raw.orEmpty())
        }
        val chunks = current.chunks.filterNot { it.id == id }
        if (chunks.isEmpty()) editor.remove(ReadingPreferenceKeys.PENDING_CHUNKS)
        else editor.putString(ReadingPreferenceKeys.PENDING_CHUNKS, encodePending(chunks))
        editor.remove(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + id)
        val recent = decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null))
            .filterNot { it == id }.toMutableList()
        recent.add(id)
        editor.putString(
            ReadingPreferenceKeys.APPLIED_CHUNKS,
            JSONArray(recent.takeLast(MAX_APPLIED_RECENT)).toString(),
        )
        editor.putBoolean(
            ReadingPreferenceKeys.PENDING_PROTECTION,
            chunks.size >= PENDING_PROTECTION_THRESHOLD,
        )
    }

    /** 清除已结算但日志早已删除的幂等标记；只在确认日志已不存在后调用。 */
    fun retireApplied(id: String): Boolean = access.transaction { _, editor ->
        editor.remove(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + id)
    }

    private fun updateState(id: String, state: PendingChunkState): Boolean = access.transaction { prefs, editor ->
        val decoded = decodePending(prefs.getString(ReadingPreferenceKeys.PENDING_CHUNKS, null))
        if (decoded.corrupt && !prefs.contains(ReadingPreferenceKeys.PENDING_CORRUPT)) {
            editor.putString(ReadingPreferenceKeys.PENDING_CORRUPT, decoded.raw.orEmpty())
        }
        if (decoded.chunks.none { it.id == id }) return@transaction
        val chunks = decoded.chunks.map { if (it.id == id) it.copy(state = state) else it }
        editor.putString(ReadingPreferenceKeys.PENDING_CHUNKS, encodePending(chunks))
    }

    private fun valid(chunk: PendingReadingChunk): Boolean =
        chunk.seconds in 1..MAX_CHUNK_SECONDS && chunk.id.isNotBlank() &&
            chunk.id.length <= MAX_CHUNK_ID && chunk.book.isNotBlank() &&
            chunk.book.length <= Limits.MAX_READING_BOOK_NAME &&
            chunk.startWallMs >= 0L && chunk.percent in -1..100 &&
            chunk.bookId.length <= MAX_CHUNK_ID && chunk.progressDelta in -1..100

    private fun encodePending(chunks: List<PendingReadingChunk>): String {
        val array = JSONArray()
        for (chunk in chunks) {
            array.put(
                JSONObject()
                    .put("id", chunk.id)
                    .put("book", chunk.book)
                    .put("seconds", chunk.seconds)
                    .put("start", chunk.startWallMs)
                    .put("pct", chunk.percent)
                    .put("bid", chunk.bookId)
                    .put("pd", chunk.progressDelta)
                    .put("st", chunk.state.name),
            )
        }
        return array.toString()
    }

    private fun decodePending(raw: String?): DecodedPending {
        if (raw.isNullOrBlank()) return DecodedPending(emptyList(), false, raw)
        return try {
            val array = JSONArray(raw)
            val chunks = (0 until array.length()).mapNotNull { index ->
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
                val bookId = item.optString("bid", "")
                    .takeIf { it.length <= MAX_CHUNK_ID }.orEmpty()
                val delta = item.optInt("pd", -1).takeIf { it in -1..100 } ?: -1
                val state = runCatching { PendingChunkState.valueOf(item.optString("st", "PENDING")) }
                    .getOrDefault(PendingChunkState.PENDING)
                PendingReadingChunk(id, book, seconds, start, percent, bookId, delta, state)
            }
            DecodedPending(chunks, chunks.size != array.length(), raw)
        } catch (_: Exception) {
            DecodedPending(emptyList(), true, raw)
        }
    }

    private fun decodeApplied(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optString(index, "").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private data class DecodedPending(
        val chunks: List<PendingReadingChunk>,
        val corrupt: Boolean,
        val raw: String?,
    )

    private companion object {
        /** 达到阈值后进入容量保护状态，但不删除任何未结算日志。 */
        const val PENDING_PROTECTION_THRESHOLD = 32
        const val MAX_CHUNK_ID = 128

        /** 日志清理后仍保留最近已结算 id，用于拒绝迟到的重复提交。 */
        const val MAX_APPLIED_RECENT = 1024

        /** 正常每 60 秒 checkpoint 一次；单条日志超过一天只可能是损坏/伪造数据。 */
        const val MAX_CHUNK_SECONDS = 24 * 60 * 60
    }
}
