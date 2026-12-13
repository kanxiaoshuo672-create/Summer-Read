package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.ReadingDays
import org.json.JSONArray
import java.time.ZoneId

/** 某一天、某一本书的阅读明细；progress 是当天新增的百分点。 */
internal data class DayBookReading(
    val date: String,
    val book: String,
    val seconds: Int,
    val progress: Int,
)

/** 备份/恢复使用的统计快照；所有维度来自同一个 reader 文件快照。 */
internal data class ReadingStatsBackupValues(
    val totalSeconds: Int,
    val days: Map<String, Int>,
    val bookSeconds: Map<String, Int>,
    val dayBooks: List<DayBookReading>,
    val lastPercent: Map<String, Int>,
)

/**
 * 阅读时长的唯一写入入口。
 *
 * 总计、单书、每日、每日单书四个维度必须一起落盘；写入使用同一个 Editor.commit。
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

    fun lastPercentStats(): Map<String, Int> = access.read { prefs ->
        val result = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (!key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) || value !is Int) continue
            val name = key.substring(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX.length)
            if (name.isNotEmpty() && value in 0..100) result[name] = value
        }
        result
    }

    /** 在一个读锁里读出统计的五个维度，避免备份时跨日期/跨书读到半写状态。 */
    fun snapshotForBackup(): ReadingStatsBackupValues = access.read { prefs ->
        val total = prefs.getInt(ReadingPreferenceKeys.TOTAL_SECONDS, 0).coerceAtLeast(0)
        val days = LinkedHashMap<String, Int>()
        val books = LinkedHashMap<String, Int>()
        val daySeconds = HashMap<Pair<String, String>, Int>()
        val dayProgress = HashMap<Pair<String, String>, Int>()
        val lastPercent = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            when {
                key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) -> {
                    val date = key.substring(ReadingPreferenceKeys.DAY_PREFIX.length)
                    if (date.isNotEmpty() && value is Int && value >= 0) days[date] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX.length)
                    if (name.isNotEmpty() && value is Int && value >= 0) books[name] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) ?: continue
                    if (value is Int && value >= 0) daySeconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) ?: continue
                    if (value is Int && value >= 0) dayProgress[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX.length)
                    if (name.isNotEmpty() && value is Int && value in 0..100) lastPercent[name] = value
                }
            }
        }
        val detailKeys = LinkedHashSet<Pair<String, String>>(daySeconds.size + dayProgress.size)
        detailKeys.addAll(daySeconds.keys)
        detailKeys.addAll(dayProgress.keys)
        val dayBooks = detailKeys.map { (date, book) ->
            DayBookReading(date, book, daySeconds[date to book] ?: 0, dayProgress[date to book] ?: 0)
        }.sortedWith(compareBy<DayBookReading> { it.date }.thenBy { it.book })
        ReadingStatsBackupValues(total, days, books, dayBooks, lastPercent)
    }

    /**
     * 整体替换统计：只清理 `sec_total` / `d:` / `sec:` / `dbs:` / `dbp:` / `lp:`。
     * 不碰阅读位置、书签、书架和设置，因此单独恢复时长不会影响其他类别。
     */
    fun replaceAll(values: ReadingStatsBackupValues): Boolean = access.transaction { prefs, editor ->
        for (key in prefs.all.keys) {
            if (key == ReadingPreferenceKeys.TOTAL_SECONDS ||
                key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) ||
                key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX)
            ) {
                editor.remove(key)
            }
        }
        editor.putInt(ReadingPreferenceKeys.TOTAL_SECONDS, values.totalSeconds.coerceAtLeast(0))
        for ((date, seconds) in values.days.entries.sortedBy { it.key }) {
            if (date.isNotEmpty() && seconds >= 0) {
                editor.putInt(ReadingPreferenceKeys.DAY_PREFIX + date, seconds)
            }
        }
        for ((name, seconds) in values.bookSeconds.entries.sortedBy { it.key }) {
            if (name.isNotEmpty() && seconds >= 0) {
                editor.putInt(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + name, seconds)
            }
        }
        for (detail in values.dayBooks.sortedWith(compareBy({ it.date }, { it.book }))) {
            if (detail.date.isEmpty() || detail.book.isEmpty()) continue
            val suffix = "${detail.date}|${detail.book}"
            editor.putInt(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + suffix, detail.seconds.coerceAtLeast(0))
            if (detail.progress >= 0) {
                editor.putInt(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX + suffix, detail.progress)
            }
        }
        for ((name, percent) in values.lastPercent.entries.sortedBy { it.key }) {
            if (name.isNotEmpty() && percent in 0..100) {
                editor.putInt(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX + name, percent)
            }
        }
    }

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

    /** 每日 × 单书的时长和新增进度；解析失败或旧键直接跳过。 */
    fun dayBookStats(): List<DayBookReading> = access.read { prefs ->
        val seconds = HashMap<Pair<String, String>, Int>()
        val progress = HashMap<Pair<String, String>, Int>()
        for ((key, value) in prefs.all) {
            if (value !is Int || value < 0) continue
            when {
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX)
                    if (entry != null) seconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX)
                    if (entry != null) progress[entry] = value
                }
            }
        }
        val keys = LinkedHashSet<Pair<String, String>>(seconds.size + progress.size)
        keys.addAll(seconds.keys)
        keys.addAll(progress.keys)
        keys.map { (date, book) ->
            DayBookReading(date, book, seconds[date to book] ?: 0, progress[date to book] ?: 0)
        }.sortedWith(compareBy<DayBookReading> { it.date }.thenBy { it.book })
    }

    /**
     * 开卷时写入一次进度基线，只在键不存在时生效。这样未统计过的新功能用户第一次
     * 结算不会把“当前已经读到的百分比”整段算成今天新读的字数。
     */
    fun ensureLastPercent(book: String, percent: Int): Boolean {
        if (percent !in 0..100) return true
        val key = ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX + book
        return access.transaction { prefs, editor ->
            if (!prefs.contains(key)) editor.putInt(key, percent)
        }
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
     *
     * [percent] 是这段阅读结束时的整书进度；用它和上一次结算的差值估算当天新增字数。
     */
    fun recordReading(
        book: String,
        seconds: Int,
        startWallMs: Long,
        chunkId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ReadingDays.zone(),
        percent: Int = -1,
    ): Boolean {
        if (seconds <= 0) return true
        if (book.isBlank() || book.length > Limits.MAX_READING_BOOK_NAME) return false
        val start = if (startWallMs <= 0 || startWallMs > nowMs) nowMs - seconds * 1000L else startWallMs
        var rejected = false
        var alreadyApplied = false
        val committed = access.transaction { prefs, editor ->
            val applied = decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null))
            if (chunkId != null && chunkId in applied) {
                alreadyApplied = true
                return@transaction
            }
            val total = prefs.getInt(ReadingPreferenceKeys.TOTAL_SECONDS, 0).coerceAtLeast(0)
            val bookKey = ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + book
            val currentBook = prefs.getInt(bookKey, 0).coerceAtLeast(0)
            if (total > Int.MAX_VALUE - seconds || currentBook > Int.MAX_VALUE - seconds) {
                rejected = true
                return@transaction
            }
            val parts = ReadingDays.split(start, seconds, zone)
            // 先检查所有会累加的目标键，再写 Editor；避免某一天溢出时留下部分更新。
            for ((key, part) in parts) {
                val dayKey = ReadingPreferenceKeys.DAY_PREFIX + key
                val dayBookKey = ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + key + "|" + book
                val day = prefs.getInt(dayKey, 0).coerceAtLeast(0)
                val dayBook = prefs.getInt(dayBookKey, 0).coerceAtLeast(0)
                if (day > Int.MAX_VALUE - part || dayBook > Int.MAX_VALUE - part) {
                    rejected = true
                    return@transaction
                }
            }
            editor.putInt(ReadingPreferenceKeys.TOTAL_SECONDS, total + seconds)
            editor.putInt(bookKey, currentBook + seconds)
            for ((key, part) in parts) {
                val dayKey = ReadingPreferenceKeys.DAY_PREFIX + key
                val dayBookKey = ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + key + "|" + book
                editor.putInt(dayKey, prefs.getInt(dayKey, 0).coerceAtLeast(0) + part)
                editor.putInt(dayBookKey, prefs.getInt(dayBookKey, 0).coerceAtLeast(0) + part)
            }
            recordProgress(prefs, editor, book, percent, parts, seconds)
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

    /**
     * 把一次结算中前进的百分点按经过的每一天拆开。只统计向前的新进度，
     * 回看/跳章不会产生新字数；`lastPercent` 仍会更新，避免下一次前进重复计数。
     */
    private fun recordProgress(
        prefs: android.content.SharedPreferences,
        editor: android.content.SharedPreferences.Editor,
        book: String,
        percent: Int,
        parts: LinkedHashMap<String, Int>,
        seconds: Int,
    ) {
        if (percent !in 0..100 || parts.isEmpty()) return
        val lastKey = ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX + book
        val last = prefs.getInt(lastKey, percent)
        if (last != percent) editor.putInt(lastKey, percent)
        val growth = (percent - last).coerceAtLeast(0)
        if (growth <= 0) return
        var remaining = growth
        val entries = parts.entries.toList()
        for ((index, entry) in entries.withIndex()) {
            val share = if (index == entries.lastIndex) {
                remaining
            } else {
                (growth.toLong() * entry.value / seconds).toInt().coerceAtMost(remaining)
            }
            if (share > 0) {
                val key = ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX + entry.key + "|" + book
                editor.putInt(key, prefs.getInt(key, 0).coerceAtLeast(0) + share)
            }
            remaining -= share
        }
    }

    private fun parseDayBook(key: String, prefix: String): Pair<String, String>? {
        if (!key.startsWith(prefix)) return null
        val rest = key.substring(prefix.length)
        val separator = rest.indexOf('|')
        if (separator <= 0 || separator >= rest.length - 1) return null
        return rest.substring(0, separator) to rest.substring(separator + 1)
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
