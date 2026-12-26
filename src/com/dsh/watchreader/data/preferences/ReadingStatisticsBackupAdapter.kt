package com.dsh.watchreader.data.preferences

/**
 * 统计数据的备份快照与恢复转换。
 *
 * 只负责“统计存储 <-> 备份值对象”的转换：读取时在一个读锁里取出全部维度，
 * 恢复时统一清理新旧统计键并写回 bookId 视图。备份格式和键协议保持不变。
 */
internal class ReadingStatisticsBackupAdapter(
    private val access: PreferenceAccess,
    private val identities: BookIdentityStore,
) {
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
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX,
                    ) ?: continue
                    if (value is Int && value >= 0) daySeconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX,
                    ) ?: continue
                    if (value is Int && value >= 0) daySeconds["id:" + entry.first to entry.second] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX,
                    ) ?: continue
                    if (value is Int && value >= 0) dayProgress[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX,
                    ) ?: continue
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
}
