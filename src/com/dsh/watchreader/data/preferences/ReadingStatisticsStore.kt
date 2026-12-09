package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.ReadingDays
import org.json.JSONArray
import java.time.ZoneId

/**
 * 阅读时长的唯一写入入口。
 *
 * 总计、单书、每日三个键必须一起落盘；写入使用同一个 Editor.commit。
 * [recordReading] 接受可选 chunkId：同一次会话增量重放时不会二次累计，用于
 * “统计已写入但待结算日志尚未删除”的崩溃场景。
 */
internal class ReadingStatisticsStore(private val access: PreferenceAccess) {
    fun totalSeconds(): Int = access.read { it.getInt(ReadingPreferenceKeys.TOTAL_SECONDS, 0) }

    fun bookSeconds(book: String): Int =
        access.read { it.getInt(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + book, 0) }

    fun daySeconds(date: String): Int =
        access.read { it.getInt(ReadingPreferenceKeys.DAY_PREFIX + date, 0) }

    fun todaySeconds(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ReadingDays.zone()): Int =
        daySeconds(ReadingDays.key(nowMs, zone))

    fun dayStats(): Map<String, Int> = access.read { prefs ->
        val result = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) || value !is Int) continue
            val date = key.substring(ReadingPreferenceKeys.DAY_PREFIX.length)
            if (date.isNotEmpty() && value >= 0) result[date] = value
        }
        result
    }

    fun bookStats(): Map<String, Int> = access.read { prefs ->
        val result = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) || value !is Int) continue
            val name = key.substring(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX.length)
            if (name.isNotEmpty() && value >= 0) result[name] = value
        }
        result
    }

    /** 已确认结算的增量 id；用于崩溃后避免重复累计。 */
    fun isSettled(chunkId: String): Boolean = access.read { prefs ->
        chunkId in decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null))
    }

    fun weekSecondsByDay(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ReadingDays.zone()): List<Int> {
        val keys = ReadingDays.weekKeys(nowMs, zone)
        val days = access.read { prefs ->
            keys.map { key -> prefs.getInt(ReadingPreferenceKeys.DAY_PREFIX + key, 0) }
        }
        return days
    }

    /**
     * 累积一段阅读。返回 false 表示本次写入未被确认，调用方必须保留增量并重试；
     * 如果同一 chunkId 已经落盘，则即使 commit 报错也返回 true。
     */
    fun recordReading(
        book: String,
        seconds: Int,
        startWallMs: Long,
        chunkId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ReadingDays.zone(),
    ): Boolean {
        if (seconds <= 0) return true
        val start = if (startWallMs <= 0 || startWallMs > nowMs) nowMs - seconds * 1000L else startWallMs
        var rejected = false
        var alreadyApplied = false
        val committed = access.transaction { prefs, editor ->
            val applied = decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null))
            if (chunkId != null && chunkId in applied) {
                alreadyApplied = true
                return@transaction
            }
            val total = prefs.getInt(ReadingPreferenceKeys.TOTAL_SECONDS, 0)
            val bookKey = ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + book
            val currentBook = prefs.getInt(bookKey, 0)
            if (total > Int.MAX_VALUE - seconds || currentBook > Int.MAX_VALUE - seconds) {
                rejected = true
                return@transaction
            }
            val parts = ReadingDays.split(start, seconds, zone)
            editor.putInt(ReadingPreferenceKeys.TOTAL_SECONDS, total + seconds)
            editor.putInt(bookKey, currentBook + seconds)
            for ((key, part) in parts) {
                val dayKey = ReadingPreferenceKeys.DAY_PREFIX + key
                editor.putInt(dayKey, prefs.getInt(dayKey, 0) + part)
            }
            pruneDays(prefs, editor, nowMs, zone)
            if (chunkId != null) {
                val next = (applied + chunkId).takeLast(MAX_APPLIED)
                editor.putString(ReadingPreferenceKeys.APPLIED_CHUNKS, JSONArray(next).toString())
            }
        }
        if (rejected) return false
        if (committed || alreadyApplied) return true
        // commit 返回 false 时状态不确定：只有在事务外确认 id 已落盘才认为成功。
        return chunkId != null && access.read { prefs ->
            chunkId in decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null))
        }
    }

    private fun pruneDays(
        prefs: android.content.SharedPreferences,
        editor: android.content.SharedPreferences.Editor,
        nowMs: Long,
        zone: ZoneId,
    ) {
        val cutoff = ReadingDays.cutoffKey(nowMs, ReadingDays.KEEP_DAYS, zone)
        for (key in prefs.all.keys) {
            if (key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) &&
                key.substring(ReadingPreferenceKeys.DAY_PREFIX.length) < cutoff
            ) {
                editor.remove(key)
            }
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

    private companion object {
        /** 只需覆盖一次崩溃后的重放；保留最近 16 个已结算 id。 */
        const val MAX_APPLIED = 16
    }
}
