package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.ReadingDays
import org.json.JSONArray
import java.security.MessageDigest
import java.time.ZoneId

/** 某一天、某一本书的阅读明细；progress 是当天新增的百分点（估算值）。 */
internal data class DayBookReading(
    val date: String,
    val book: String,
    val seconds: Int,
    val progress: Int,
    /** 新版权威身份；旧版兼容路径可能为空。 */
    val bookId: String = "",
)

/** 备份/恢复使用的统计快照；所有维度来自同一个 reader 文件快照。 */
internal data class ReadingStatsBackupValues(
    val totalSeconds: Int,
    val days: Map<String, Int>,
    val bookSeconds: Map<String, Int>,
    val dayBooks: List<DayBookReading>,
    val lastPercent: Map<String, Int>,
    /** 新版稳定身份视图；旧备份没有这些字段时为空。 */
    val bookSecondsById: Map<String, Int> = emptyMap(),
    val dayBooksById: List<DayBookReading> = emptyList(),
    val lastPercentById: Map<String, Int> = emptyMap(),
    val titlesById: Map<String, String> = emptyMap(),
)

/**
 * 阅读时长的唯一写入入口。
 *
 * 总时长、每日时长、单书（按 bookId）、每日单书、进度基线在同一事务中落盘。
 * 旧版按书名的键保留不删，由 [migrateLegacy] 幂等迁移到 bookId；迁移 ledger 与
 * 统计写入共享同一个 Editor，因此失败重跑不会重复累计。
 */
internal class ReadingStatisticsStore(
    private val access: PreferenceAccess,
    private val identities: BookIdentityStore = BookIdentityStore(access),
) {
    fun bookIdFor(book: String): String? = identities.idFor(book)

    fun titleFor(bookId: String): String? = identities.titleOf(bookId)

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

    /** 在一个读锁里读出统计的全部维度，避免备份时跨日期/跨书读到半写状态。 */
    fun snapshotForBackup(): ReadingStatsBackupValues = access.read { prefs ->
        val total = prefs.getInt(ReadingPreferenceKeys.TOTAL_SECONDS, 0).coerceAtLeast(0)
        val days = LinkedHashMap<String, Int>()
        val legacyBooks = LinkedHashMap<String, Int>()
        val booksById = LinkedHashMap<String, Int>()
        val daySeconds = HashMap<Pair<String, String>, Int>()
        val dayProgress = HashMap<Pair<String, String>, Int>()
        val legacyPercent = LinkedHashMap<String, Int>()
        val percentById = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            when {
                key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) -> {
                    val date = key.substring(ReadingPreferenceKeys.DAY_PREFIX.length)
                    if (date.isNotEmpty() && value is Int && value >= 0) days[date] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX.length)
                    if (name.isNotEmpty() && value is Int && value >= 0) legacyBooks[name] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX.length)
                    if (id.isNotEmpty() && value is Int && value >= 0) booksById[id] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) ?: continue
                    if (value is Int && value >= 0) daySeconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) ?: continue
                    if (value is Int && value >= 0) daySeconds["id:" + entry.first to entry.second] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) ?: continue
                    if (value is Int && value >= 0) dayProgress[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) ?: continue
                    if (value is Int && value >= 0) dayProgress["id:" + entry.first to entry.second] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX.length)
                    if (name.isNotEmpty() && value is Int && value in 0..100) legacyPercent[name] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX.length)
                    if (id.isNotEmpty() && value is Int && value in 0..100) percentById[id] = value
                }
            }
        }
        // 保留旧版按书名明细（用于旧代码/校验），同时优先提供按 bookId 的权威视图。
        val detailKeys = LinkedHashSet<Pair<String, String>>(daySeconds.size + dayProgress.size)
        detailKeys.addAll(daySeconds.keys)
        detailKeys.addAll(dayProgress.keys)
        val legacyDayBooks = detailKeys.filter { !it.first.startsWith("id:") }.map { (date, book) ->
            DayBookReading(date, book, daySeconds[date to book] ?: 0, dayProgress[date to book] ?: 0)
        }.sortedWith(compareBy<DayBookReading> { it.date }.thenBy { it.book })
        val dayBooksById = detailKeys.filter { it.first.startsWith("id:") }.map { (key, id) ->
            val date = key.substring(3)
            DayBookReading(
                date, identities.titleOf(id) ?: id,
                daySeconds[key to id] ?: 0, dayProgress[key to id] ?: 0, id,
            )
        }.sortedWith(compareBy<DayBookReading> { it.date }.thenBy { it.bookId }.thenBy { it.book })
        val dayBooks = if (legacyDayBooks.isEmpty()) {
            dayBooksById.map { it.copy(bookId = "") }
        } else {
            legacyDayBooks
        }
        val titles = identities.titles()
        val nameOf = { id: String -> titles[id] ?: id }
        val visibleBooks = LinkedHashMap<String, Int>()
        for ((id, seconds) in booksById) {
            val name = nameOf(id)
            visibleBooks[name] = (visibleBooks[name] ?: 0) + seconds
        }
        if (booksById.isEmpty()) visibleBooks.putAll(legacyBooks)
        val visiblePercent = LinkedHashMap<String, Int>()
        for ((id, percent) in percentById) visiblePercent[nameOf(id)] = percent
        if (percentById.isEmpty()) visiblePercent.putAll(legacyPercent)
        ReadingStatsBackupValues(
            totalSeconds = total,
            days = days,
            bookSeconds = visibleBooks,
            dayBooks = dayBooks,
            lastPercent = visiblePercent,
            bookSecondsById = booksById,
            dayBooksById = dayBooksById,
            lastPercentById = percentById,
            titlesById = titles,
        )
    }

    /**
     * 整体替换统计：只清理 `sec_total` / `d:` 以及新旧单书/每日明细/进度键。
     * 不碰阅读位置、书签、书架和设置。
     */
    fun replaceAll(values: ReadingStatsBackupValues): Boolean {
        val prepared = prepareRestoreValues(values) ?: return false
        return access.transaction { prefs, editor ->
            for (key in prefs.all.keys) {
                if (key == ReadingPreferenceKeys.TOTAL_SECONDS ||
                    key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX)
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
            for ((id, seconds) in prepared.books.entries.sortedBy { it.key }) {
                editor.putInt(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + id, seconds)
            }
            for (detail in prepared.dayBooks.sortedWith(compareBy({ it.date }, { it.bookId }))) {
                if (detail.date.isEmpty() || detail.bookId.isEmpty()) continue
                val suffix = "${detail.date}|${detail.bookId}"
                editor.putInt(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + suffix, detail.seconds)
                if (detail.progress >= 0) {
                    editor.putInt(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + suffix, detail.progress)
                }
            }
            for ((id, percent) in prepared.lastPercent.entries.sortedBy { it.key }) {
                if (percent in 0..100) {
                    editor.putInt(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX + id, percent)
                }
            }
            for ((id, title) in prepared.titles.entries.sortedBy { it.key }) {
                if (id.isNotEmpty() && title.isNotEmpty()) {
                    editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + id, title)
                }
            }
        }
    }

    private data class PreparedRestore(
        val books: Map<String, Int>,
        val dayBooks: List<DayBookReading>,
        val lastPercent: Map<String, Int>,
        val titles: Map<String, String>,
    )

    private fun prepareRestoreValues(values: ReadingStatsBackupValues): PreparedRestore? {
        val hasById = values.bookSecondsById.isNotEmpty() || values.dayBooksById.isNotEmpty() ||
            values.lastPercentById.isNotEmpty()
        if (hasById) {
            return PreparedRestore(
                books = values.bookSecondsById,
                dayBooks = values.dayBooksById,
                lastPercent = values.lastPercentById,
                titles = values.titlesById,
            )
        }
        val books = LinkedHashMap<String, Int>()
        val titles = LinkedHashMap<String, String>()
        val nameToId = HashMap<String, String>()
        for ((name, seconds) in values.bookSeconds.entries.sortedBy { it.key }) {
            val id = identities.idFor(name) ?: return null
            nameToId[name] = id
            books[id] = seconds
            titles[id] = name
        }
        val dayBooks = values.dayBooks.mapNotNull { detail ->
            val id = nameToId[detail.book] ?: identities.idFor(detail.book) ?: return null
            titles.putIfAbsent(id, detail.book)
            DayBookReading(detail.date, detail.book, detail.seconds, detail.progress, id)
        }
        val lastPercent = LinkedHashMap<String, Int>()
        for ((name, percent) in values.lastPercent) {
            val id = nameToId[name] ?: identities.idFor(name) ?: return null
            titles.putIfAbsent(id, name)
            lastPercent[id] = percent
        }
        return PreparedRestore(books, dayBooks, lastPercent, titles)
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
                    val entry = parseDayBook(key, ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX)
                    if (entry != null) seconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX)
                    if (entry != null) progress[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX)
                    if (entry != null) legacySeconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX)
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

    /** 已确认结算的增量 id；兼容旧版列表和新版逐条标记。 */
    fun isSettled(chunkId: String): Boolean = access.read { prefs ->
        prefs.getBoolean(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + chunkId, false) ||
            chunkId in decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null))
    }

    fun settledIds(): Set<String> = access.read { prefs ->
        val result = LinkedHashSet<String>()
        for ((key, value) in prefs.all) {
            if (key.startsWith(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX) && value == true) {
                result.add(key.substring(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX.length))
            }
        }
        result.addAll(decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null)))
        result
    }

    /** 日志已确认删除后清理对应幂等标记，防止标记无限增长。 */
    fun retireSettled(chunkId: String): Boolean = access.transaction { _, editor ->
        editor.remove(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX + chunkId)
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
                    chunkId in decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null)))
            ) {
                alreadyApplied = true
                return@transaction
            }
            val resolvedId = id ?: run {
                rejected = true
                return@transaction
            }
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
                chunkId in decodeApplied(prefs.getString(ReadingPreferenceKeys.APPLIED_CHUNKS, null))
        }
    }

    /**
     * 把一次结算中连续前进的百分点按经过的每一天拆开。回看/跳转由协调器在
     * progressDelta 中剔除；`lastPercent` 保持高水位，避免回看后重复计数。
     */
    private fun recordProgress(
        prefs: android.content.SharedPreferences,
        editor: android.content.SharedPreferences.Editor,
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

    /**
     * 旧版按书名统计迁移到 bookId。每条旧键都有独立 ledger，ledger 与目标统计
     * 在同一事务写入；只有全部新数据写入并验证后，才单独写入迁移完成标记。
     * 旧键始终保留，迁移失败可无限次安全重跑。
     */
    fun migrateLegacy(knownBooks: Set<String> = emptySet()): Boolean {
        val targetIds = HashMap<String, String>()
        val entries = access.read { prefs -> collectLegacyEntries(prefs, knownBooks, targetIds) }
        if (entries.isEmpty()) return true
        // 先确保展示标题存在；这不是统计身份，失败不阻断后续统计迁移。
        for ((name, id) in targetIds) {
            if (identities.titleOf(id).isNullOrBlank()) {
                identities.setTitle(id, if (id.startsWith(LEGACY_PREFIX)) "历史汇总：$name" else name)
            }
        }
        val marker = access.read { prefs ->
            prefs.getBoolean(ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION, false)
        }
        val hasUnapplied = access.read { prefs ->
            entries.any { !prefs.getBoolean(ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX + it.legacyKey, false) }
        }
        if (!hasUnapplied) {
            if (marker) return true
            if (!verifyMigration(entries)) return false
            return access.transaction { _, editor ->
                editor.putBoolean(ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION, true)
            }
        }
        var pending = false
        val committed = access.transaction { prefs, editor ->
            val targetBooks = LinkedHashMap<String, Long>()
            val targetDaySeconds = LinkedHashMap<Pair<String, String>, Long>()
            val targetDayProgress = LinkedHashMap<Pair<String, String>, Long>()
            val targetLastPercent = LinkedHashMap<String, Int>()
            for (entry in entries) {
                val ledger = ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX + entry.legacyKey
                if (prefs.getBoolean(ledger, false)) continue
                pending = true
                when (entry.kind) {
                    LegacyKind.BOOK_SECONDS -> {
                        targetBooks[entry.targetId] = (targetBooks[entry.targetId] ?: 0L) + entry.value
                    }
                    LegacyKind.DAY_SECONDS -> {
                        val key = entry.date to entry.targetId
                        targetDaySeconds[key] = (targetDaySeconds[key] ?: 0L) + entry.value
                    }
                    LegacyKind.DAY_PROGRESS -> {
                        val key = entry.date to entry.targetId
                        targetDayProgress[key] = (targetDayProgress[key] ?: 0L) + entry.value
                    }
                    LegacyKind.LAST_PERCENT -> {
                        val current = targetLastPercent[entry.targetId]
                        if (current == null || entry.value > current) targetLastPercent[entry.targetId] = entry.value
                    }
                }
                editor.putBoolean(ledger, true)
            }
            for ((id, add) in targetBooks) {
                val key = ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + id
                val current = prefs.getInt(key, 0).coerceAtLeast(0)
                editor.putInt(key, safeAdd(current, add))
            }
            for ((key, add) in targetDaySeconds) {
                val statKey = ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + key.first + "|" + key.second
                editor.putInt(statKey, safeAdd(prefs.getInt(statKey, 0).coerceAtLeast(0), add))
            }
            for ((key, add) in targetDayProgress) {
                val statKey = ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + key.first + "|" + key.second
                editor.putInt(statKey, safeAdd(prefs.getInt(statKey, 0).coerceAtLeast(0), add))
            }
            for ((id, percent) in targetLastPercent) {
                val statKey = ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX + id
                if (!prefs.contains(statKey)) editor.putInt(statKey, percent)
            }
        }
        if (!committed) return false
        if (!pending && marker) return true
        if (!verifyMigration(entries)) return false
        return access.transaction { _, editor ->
            editor.putBoolean(ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION, true)
        }
    }

    private fun collectLegacyEntries(
        prefs: android.content.SharedPreferences,
        knownBooks: Set<String>,
        targetIds: MutableMap<String, String>,
    ): List<LegacyEntry> {
        val result = ArrayList<LegacyEntry>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (value !is Int) continue
            when {
                key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) && value >= 0 -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX.length)
                    if (name.isNotEmpty()) {
                        result.add(LegacyEntry(LegacyKind.BOOK_SECONDS, key, name, "", value,
                            targetId(name, knownBooks, targetIds)))
                    }
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) && value in 0..100 -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX.length)
                    if (name.isNotEmpty()) {
                        result.add(LegacyEntry(LegacyKind.LAST_PERCENT, key, name, "", value,
                            targetId(name, knownBooks, targetIds)))
                    }
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) && value >= 0 -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX)
                    if (entry != null) {
                        result.add(LegacyEntry(LegacyKind.DAY_SECONDS, key, entry.second, entry.first, value,
                            targetId(entry.second, knownBooks, targetIds)))
                    }
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) && value >= 0 -> {
                    val entry = parseDayBook(key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX)
                    if (entry != null) {
                        result.add(LegacyEntry(LegacyKind.DAY_PROGRESS, key, entry.second, entry.first, value,
                            targetId(entry.second, knownBooks, targetIds)))
                    }
                }
            }
        }
        return result
    }

    private fun targetId(name: String, knownBooks: Set<String>, cache: MutableMap<String, String>): String =
        cache.getOrPut(name) {
            identities.idOf(name)?.let { return@getOrPut it }
            if (name in knownBooks) {
                identities.idFor(name) ?: legacyId(name)
            } else {
                legacyId(name)
            }
        }

    private fun verifyMigration(entries: List<LegacyEntry>): Boolean {
        val books = HashMap<String, Long>()
        val days = HashMap<Pair<String, String>, Long>()
        val progress = HashMap<Pair<String, String>, Long>()
        for (entry in entries) {
            when (entry.kind) {
                LegacyKind.BOOK_SECONDS -> books[entry.targetId] = (books[entry.targetId] ?: 0L) + entry.value
                LegacyKind.DAY_SECONDS ->
                    days[entry.date to entry.targetId] = (days[entry.date to entry.targetId] ?: 0L) + entry.value
                LegacyKind.DAY_PROGRESS ->
                    progress[entry.date to entry.targetId] = (progress[entry.date to entry.targetId] ?: 0L) + entry.value
                LegacyKind.LAST_PERCENT -> Unit
            }
        }
        return access.read { prefs ->
            books.all { (id, expected) ->
                prefs.getInt(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + id, 0) >= expected
            } &&
                days.all { (key, expected) ->
                    prefs.getInt(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + key.first + "|" + key.second, 0) >= expected
                } &&
                progress.all { (key, expected) ->
                    prefs.getInt(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + key.first + "|" + key.second, 0) >= expected
                }
        }
    }

    private fun safeAdd(current: Int, add: Long): Int = (current.toLong() + add).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private enum class LegacyKind { BOOK_SECONDS, DAY_SECONDS, DAY_PROGRESS, LAST_PERCENT }

    private data class LegacyEntry(
        val kind: LegacyKind,
        val legacyKey: String,
        val name: String,
        val date: String,
        val value: Int,
        val targetId: String,
    )

    private fun legacyId(name: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        return LEGACY_PREFIX + digest.take(16).joinToString("") { "%02x".format(it) }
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
        const val LEGACY_PREFIX = "legacy:"
        const val MAX_BOOK_ID = 128
    }
}
