package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.data.ReadingDays
import java.time.ZoneId

/**
 * 阅读统计的只读查询。
 *
 * 本类不提供任何写入接口；所有统计变更仍由 [ReadingStatisticsStore] 协调。
 * 查询在同一个 [PreferenceAccess] 读锁内读取单次快照，避免把跨日期、跨书的
 * 数据读成半写状态。旧版按书名的键在新版数据缺失时继续作为兼容来源。
 */
internal class ReadingStatisticsQuery(
    private val access: PreferenceAccess,
    private val identities: BookIdentityStore,
) {
    fun totalSeconds(): Int = access.read { it.getInt(ReadingPreferenceKeys.TOTAL_SECONDS, 0) }

    /** 兼容旧调用：按当前别名解析 bookId，再读新版键。 */
    fun bookSeconds(book: String): Int {
        val id = identities.idOf(book)
        return access.read { prefs ->
            if (id != null) {
                val key = ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + id
                if (prefs.contains(key)) prefs.getInt(key, 0).coerceAtLeast(0)
                else prefs.getInt(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + book, 0).coerceAtLeast(0)
            } else {
                prefs.getInt(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + book, 0).coerceAtLeast(0)
            }
        }
    }

    fun bookSecondsById(bookId: String): Int =
        access.read { it.getInt(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + bookId, 0).coerceAtLeast(0) }

    fun daySeconds(date: String): Int =
        access.read { it.getInt(ReadingPreferenceKeys.DAY_PREFIX + date, 0) }

    fun todaySeconds(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ReadingDays.zone()): Int =
        daySeconds(ReadingDays.key(nowMs, zone))

    /** 进度基线（bookId 视图），供会话协调器恢复高水位。 */
    fun lastPercentById(bookId: String): Int? = access.read { prefs ->
        val key = ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX + bookId
        if (prefs.contains(key)) prefs.getInt(key, -1).takeIf { it in 0..100 } else null
    }

    fun lastPercentStats(): Map<String, Int> = access.read { prefs ->
        val byId = LinkedHashMap<String, Int>()
        val legacy = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (value !is Int || value !in 0..100) continue
            when {
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX.length)
                    if (id.isNotEmpty()) byId[id] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX.length)
                    if (name.isNotEmpty()) legacy[name] = value
                }
            }
        }
        if (byId.isEmpty()) return@read legacy
        val result = LinkedHashMap<String, Int>()
        val seen = HashSet<String>()
        for ((id, percent) in byId.entries.sortedBy { identities.titleOf(it.key).orEmpty() + it.key }) {
            val title = identities.titleOf(id) ?: id
            result[if (seen.add(title)) title else "$title#${id.take(8)}"] = percent
        }
        result
    }

    fun lastPercentByIdSnapshot(): Map<String, Int> = access.read { prefs ->
        val result = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (!key.startsWith(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX) || value !is Int) continue
            val id = key.substring(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX.length)
            if (id.isNotEmpty() && value in 0..100) result[id] = value
        }
        result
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

    /** 兼容旧调用：展示名 -> 时长；同名书籍会以 `#短身份` 区分，绝不合并。 */
    fun bookStats(): Map<String, Int> = access.read { prefs ->
        val byId = LinkedHashMap<String, Int>()
        val legacy = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all) {
            when {
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX) && value is Int && value >= 0 -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX.length)
                    if (id.isNotEmpty()) byId[id] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) && value is Int && value >= 0 -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX.length)
                    if (name.isNotEmpty()) legacy[name] = value
                }
            }
        }
        val result = LinkedHashMap<String, Int>()
        if (byId.isNotEmpty()) {
            val seen = HashSet<String>()
            for ((id, seconds) in byId.entries.sortedBy { identities.titleOf(it.key).orEmpty() + it.key }) {
                val title = identities.titleOf(id) ?: id
                val key = if (seen.add(title)) title else "$title#${id.take(8)}"
                result[key] = seconds
            }
            return@read result
        }
        result.putAll(legacy)
        result
    }

    fun bookStatsById(): Map<String, Int> = access.read { prefs ->
        val result = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (!key.startsWith(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX) || value !is Int) continue
            val id = key.substring(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX.length)
            if (id.isNotEmpty() && value >= 0) result[id] = value
        }
        result
    }

    /** 每日 × 单书的时长和新增进度；解析失败或旧键直接跳过。 */
    fun dayBookStats(): List<DayBookReading> = access.read { prefs ->
        val seconds = HashMap<Pair<String, String>, Int>()
        val progress = HashMap<Pair<String, String>, Int>()
        val legacySeconds = HashMap<Pair<String, String>, Int>()
        val legacyProgress = HashMap<Pair<String, String>, Int>()
        for ((key, value) in prefs.all) {
            if (value !is Int || value < 0) continue
            when {
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX,
                    )
                    if (entry != null) seconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX,
                    )
                    if (entry != null) progress[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX,
                    )
                    if (entry != null) legacySeconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX,
                    )
                    if (entry != null) legacyProgress[entry] = value
                }
            }
        }
        if (seconds.isEmpty() && progress.isEmpty()) {
            val keys = LinkedHashSet<Pair<String, String>>(legacySeconds.size + legacyProgress.size)
            keys.addAll(legacySeconds.keys)
            keys.addAll(legacyProgress.keys)
            return@read keys.map { (date, book) ->
                DayBookReading(
                    date, book, legacySeconds[date to book] ?: 0, legacyProgress[date to book] ?: 0,
                )
            }.sortedWith(compareBy<DayBookReading> { it.date }.thenBy { it.book })
        }
        val keys = LinkedHashSet<Pair<String, String>>(seconds.size + progress.size)
        keys.addAll(seconds.keys)
        keys.addAll(progress.keys)
        keys.map { (date, id) ->
            DayBookReading(
                date, identities.titleOf(id) ?: id,
                seconds[date to id] ?: 0, progress[date to id] ?: 0, id,
            )
        }.sortedWith(compareBy<DayBookReading> { it.date }.thenBy { it.book })
    }

    /** 已确认结算的增量 id；兼容旧版列表和新版逐条标记。 */
    fun isSettled(chunkId: String): Boolean = access.read { prefs ->
        prefs.getBoolean(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + chunkId, false) ||
            chunkId in ReadingStatisticsParsing.decodeApplied(
                prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null),
            )
    }

    fun settledIds(): Set<String> = access.read { prefs ->
        val result = LinkedHashSet<String>()
        for ((key, value) in prefs.all) {
            if (key.startsWith(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX) && value == true) {
                result.add(key.substring(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX.length))
            }
        }
        result.addAll(
            ReadingStatisticsParsing.decodeApplied(
                prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null),
            ),
        )
        result
    }

    fun weekSecondsByDay(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ReadingDays.zone()): List<Int> =
        weekSecondsByDay(0, nowMs, zone)

    /** 按周偏移读取 7 天；存储仍复用既有 DAY_PREFIX + yyyy-MM-dd 键，不改落盘结构。 */
    fun weekSecondsByDay(
        weekOffset: Int,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ReadingDays.zone(),
    ): List<Int> {
        val keys = ReadingDays.weekKeys(weekOffset, nowMs, zone)
        return access.read { prefs ->
            keys.map { key -> prefs.getInt(ReadingPreferenceKeys.DAY_PREFIX + key, 0) }
        }
    }
}
