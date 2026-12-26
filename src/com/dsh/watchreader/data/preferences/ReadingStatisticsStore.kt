package com.dsh.watchreader.data.preferences

import android.content.SharedPreferences
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.ReadingDays
import java.time.ZoneId

/**
 * 阅读统计的统一数据访问与协调入口。
 *
 * 日常写入（[recordReading] / [ensureLastPercent] / [retireSettled]）只经过本类；
 * 查询委托给 [ReadingStatisticsQuery]，旧数据迁移委托给 [ReadingStatisticsMigration]，
 * 备份与恢复转换委托给 [ReadingStatisticsBackupAdapter]。四者共享同一份
 * [PreferenceAccess] 文件锁，不各自持锁，也不各自定义键协议。
 */
internal class ReadingStatisticsStore(
    private val access: PreferenceAccess,
    private val identities: BookIdentityStore = BookIdentityStore(access),
) {
    private val query = ReadingStatisticsQuery(access, identities)
    private val migration = ReadingStatisticsMigration(access, identities)
    private val backup = ReadingStatisticsBackupAdapter(access, identities)

    fun bookIdFor(book: String): String? = identities.idFor(book)

    fun titleFor(bookId: String): String? = identities.titleOf(bookId)

    // ------------------------------------------------------------------ 只读查询

    fun totalSeconds(): Int = query.totalSeconds()

    /** 兼容旧调用：按当前别名解析 bookId，再读新版键。 */
    fun bookSeconds(book: String): Int = query.bookSeconds(book)

    fun bookSecondsById(bookId: String): Int = query.bookSecondsById(bookId)

    fun daySeconds(date: String): Int = query.daySeconds(date)

    fun todaySeconds(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ReadingDays.zone()): Int =
        query.todaySeconds(nowMs, zone)

    /** 进度基线（bookId 视图），供会话协调器恢复高水位。 */
    fun lastPercentById(bookId: String): Int? = query.lastPercentById(bookId)

    fun lastPercentStats(): Map<String, Int> = query.lastPercentStats()

    fun lastPercentByIdSnapshot(): Map<String, Int> = query.lastPercentByIdSnapshot()

    fun dayStats(): Map<String, Int> = query.dayStats()

    /** 兼容旧调用：展示名 -> 时长；同名书籍会以 `#短身份` 区分，绝不合并。 */
    fun bookStats(): Map<String, Int> = query.bookStats()

    fun bookStatsById(): Map<String, Int> = query.bookStatsById()

    /** 每日 × 单书的时长和新增进度；解析失败或旧键直接跳过。 */
    fun dayBookStats(): List<DayBookReading> = query.dayBookStats()

    /** 已确认结算的增量 id；兼容旧版列表和新版逐条标记。 */
    fun isSettled(chunkId: String): Boolean = query.isSettled(chunkId)

    fun settledIds(): Set<String> = query.settledIds()

    fun weekSecondsByDay(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ReadingDays.zone()): List<Int> =
        query.weekSecondsByDay(nowMs, zone)

    /** 按周偏移读取 7 天；存储仍复用既有 DAY_PREFIX + yyyy-MM-dd 键，不改落盘结构。 */
    fun weekSecondsByDay(
        weekOffset: Int,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ReadingDays.zone(),
    ): List<Int> = query.weekSecondsByDay(weekOffset, nowMs, zone)

    // ------------------------------------------------------------------ 备份与迁移

    /** 在一个读锁里读出统计的全部维度，避免备份时跨日期/跨书读到半写状态。 */
    fun snapshotForBackup(): ReadingStatsBackupValues = backup.snapshotForBackup()

    /**
     * 整体替换统计：只清理 `sec_total` / `d:` 以及新旧单书/每日明细/进度键。
     * 不碰阅读位置、书签、书架和设置。
     */
    fun replaceAll(values: ReadingStatsBackupValues): Boolean = backup.replaceAll(values)

    /**
     * 旧版按书名统计迁移到 bookId。每条旧键都有独立 ledger，ledger 与目标统计
     * 在同一事务写入；只有全部新数据写入并验证后，才单独写入迁移完成标记。
     * 旧键始终保留，迁移失败可无限次安全重跑。
     */
    fun migrateLegacy(knownBooks: Set<String> = emptySet()): Boolean = migration.migrateLegacy(knownBooks)

    // ------------------------------------------------------------------ 写入协调

    /**
     * 开卷时写入一次进度基线，只在键不存在时生效。这样未统计过的新功能用户第一次
     * 结算不会把“当前已经读到的百分比”整段算成今天新读的字数。
     */
    fun ensureLastPercent(book: String, percent: Int): Boolean {
        if (percent !in 0..100) return true
        if (!migrateLegacy(setOf(book))) return false
        val id = identities.idFor(book) ?: return false
        val key = ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX + id
        return access.transaction { prefs, editor ->
            if (!prefs.contains(key)) editor.putInt(key, percent)
        }
    }

    /** 日志已确认删除后清理对应幂等标记，防止标记无限增长。 */
    fun retireSettled(chunkId: String): Boolean = access.transaction { _, editor ->
        editor.remove(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + chunkId)
    }

    /**
     * 累积一段阅读。返回 false 表示本次写入未被确认，调用方必须保留增量并重试；
     * 同一 chunkId 已落盘时即使 commit 报错也返回 true。
     *
     * [progressDelta] 是本次由会话协调器确认的“连续向前”百分点；-1 表示旧调用，
     * 仍按当前百分比与上次基线的差值计算。百分比本身不再直接等同于阅读字数。
     */
    fun recordReading(
        book: String,
        seconds: Int,
        startWallMs: Long,
        chunkId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ReadingDays.zone(),
        percent: Int = -1,
        bookId: String? = null,
        progressDelta: Int = -1,
    ): Boolean {
        if (seconds <= 0) return true
        if (book.isBlank() || book.length > Limits.MAX_READING_BOOK_NAME) return false
        if (!migrateLegacy(setOf(book))) return false
        val suppliedId = bookId?.takeIf { it.isNotBlank() && it.length <= MAX_BOOK_ID }
        val start = if (startWallMs <= 0 || startWallMs > nowMs) nowMs - seconds * 1000L else startWallMs
        var rejected = false
        var alreadyApplied = false
        val committed = access.transaction { prefs, editor ->
            var id = suppliedId ?: prefs.getString(
                ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + book, null,
            )?.takeIf { it.isNotBlank() && it.length <= MAX_BOOK_ID }
            if (id == null) {
                id = identities.freshId()
                if (id == null) {
                    rejected = true
                    return@transaction
                }
                editor.putString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + book, id)
                editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + id, book)
            }
            if (chunkId != null && (prefs.getBoolean(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + chunkId, false) ||
                    chunkId in ReadingStatisticsParsing.decodeApplied(
                        prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null),
                    ))
            ) {
                alreadyApplied = true
                return@transaction
            }
            val resolvedId = id
            val total = prefs.getInt(ReadingPreferenceKeys.TOTAL_SECONDS, 0).coerceAtLeast(0)
            val bookKey = ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + resolvedId
            val currentBook = prefs.getInt(bookKey, 0).coerceAtLeast(0)
            if (total > Int.MAX_VALUE - seconds || currentBook > Int.MAX_VALUE - seconds) {
                rejected = true
                return@transaction
            }
            val parts = ReadingDays.split(start, seconds, zone)
            for ((key, part) in parts) {
                val dayKey = ReadingPreferenceKeys.DAY_PREFIX + key
                val dayBookKey = ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + key + "|" + resolvedId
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
                val dayBookKey = ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + key + "|" + resolvedId
                editor.putInt(dayKey, prefs.getInt(dayKey, 0).coerceAtLeast(0) + part)
                editor.putInt(dayBookKey, prefs.getInt(dayBookKey, 0).coerceAtLeast(0) + part)
            }
            if (prefs.getString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + resolvedId, null) != book) {
                editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + resolvedId, book)
            }
            recordProgress(prefs, editor, resolvedId, percent, parts, seconds, progressDelta)
            if (chunkId != null) {
                editor.putBoolean(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + chunkId, true)
            }
        }
        if (rejected) return false
        if (committed || alreadyApplied) return true
        return chunkId != null && access.read { prefs ->
            prefs.getBoolean(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + chunkId, false) ||
                chunkId in ReadingStatisticsParsing.decodeApplied(
                    prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null),
                )
        }
    }

    /**
     * 把一次结算中连续前进的百分点按经过的每一天拆开。回看/跳转由协调器在
     * progressDelta 中剔除；`lastPercent` 保持高水位，避免回看后重复计数。
     */
    private fun recordProgress(
        prefs: SharedPreferences,
        editor: SharedPreferences.Editor,
        bookId: String,
        percent: Int,
        parts: LinkedHashMap<String, Int>,
        seconds: Int,
        progressDelta: Int,
    ) {
        if (percent !in 0..100 || parts.isEmpty()) return
        val lastKey = ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX + bookId
        val last = if (prefs.contains(lastKey)) prefs.getInt(lastKey, 0) else percent
        if (percent > last) editor.putInt(lastKey, percent)
        val growth = if (progressDelta >= 0) progressDelta else (percent - last).coerceAtLeast(0)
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
                val key = ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + entry.key + "|" + bookId
                editor.putInt(key, prefs.getInt(key, 0).coerceAtLeast(0) + share)
            }
            remaining -= share
        }
    }

    private companion object {
        const val MAX_BOOK_ID = 128
    }
}
