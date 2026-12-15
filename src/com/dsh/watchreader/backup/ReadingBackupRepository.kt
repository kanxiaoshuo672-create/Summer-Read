package com.dsh.watchreader.backup

import android.content.Context
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.data.preferences.PreferenceAccess
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReadingCollectionsCodec
import com.dsh.watchreader.data.preferences.ReadingPreferenceKeys

/** 只暴露备份事务需要的键值读写能力，便于在 JVM 测试中注入内存实现。 */
internal interface ReadingKeyValueStore {
    fun snapshot(): Map<String, Any?>
    fun commit(removals: Collection<String>, puts: Map<String, Any?>): Boolean
}

/**
 * 生产实现：一次 commit 替换所有阅读数据键。
 *
 * 与 ReadingStatisticsStore 共用 PreferenceAccess 的事务锁，保证“会话
 * checkpoint”和“恢复快照/写入”不会交错。设置、书签、置顶、书架顺序都不在
 * readingKeys 内。
 */
internal class SharedPreferencesReadingStore(
    private val access: PreferenceAccess,
) : ReadingKeyValueStore {
    override fun snapshot(): Map<String, Any?> = access.snapshot()

    override fun commit(removals: Collection<String>, puts: Map<String, Any?>): Boolean =
        access.transaction { _, editor ->
            for (key in removals) editor.remove(key)
            for ((key, value) in puts) {
                when (value) {
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> {
                        val values = value.filterIsInstance<String>().toSet()
                        editor.putStringSet(key, values)
                    }
                    null -> editor.remove(key)
                }
            }
        }
}

internal object ReadingKeys {
    const val LAST_BOOK = ReadingPreferenceKeys.LAST_BOOK
    const val READING_ACTIVE = ReadingPreferenceKeys.READING_ACTIVE

    private const val CHAPTER = ReadingPreferenceKeys.CHAPTER_PREFIX
    private const val OFFSET = ReadingPreferenceKeys.OFFSET_PREFIX
    private const val PERCENT = ReadingPreferenceKeys.PERCENT_PREFIX
    private const val TITLE = ReadingPreferenceKeys.TITLE_PREFIX
    private const val LAST_READ = ReadingPreferenceKeys.LAST_READ_PREFIX
    private const val LEGACY_OFFSET = ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX

    fun isReadingKey(key: String): Boolean =
        key == LAST_BOOK ||
            key == READING_ACTIVE ||
            key == ReadingPreferenceKeys.TOTAL_SECONDS ||
            key == ReadingBackupFormat.PENDING_KEY ||
            key == ReadingPreferenceKeys.PENDING_CHUNKS ||
            key == ReadingPreferenceKeys.COLLECTIONS ||
            key == ReadingPreferenceKeys.APPLIED_CHUNKS ||
            key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) ||
            key.startsWith(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX) ||
            key == ReadingPreferenceKeys.PENDING_PROTECTION ||
            key.startsWith(ReadingPreferenceKeys.APPLIED_CHUNK_PREFIX) ||
            key == ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION ||
            key.startsWith(ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX) ||
            key.startsWith(CHAPTER) ||
            key.startsWith(OFFSET) ||
            key.startsWith(PERCENT) ||
            key.startsWith(TITLE) ||
            key.startsWith(LAST_READ) ||
            key.startsWith(LEGACY_OFFSET)

    fun hasAnyProgress(keys: Set<String>, name: String): Boolean =
        keys.contains("$CHAPTER$name") ||
            keys.contains("$OFFSET$name") ||
            keys.contains("$PERCENT$name") ||
            keys.contains("$TITLE$name") ||
            keys.contains("$LAST_READ$name")
}

/**
 * 阅读数据的唯一持久化入口。
 *
 * 恢复时先保存完整快照，再用一个 Editor 写入；失败会尝试把阅读数据回滚到快照。
 * 设置、书签、置顶、书架顺序不在事务范围内。
 */
internal class ReadingBackupRepository(private val store: ReadingKeyValueStore) {
    constructor(context: Context) : this(SharedPreferencesReadingStore(PreferenceFiles.reader(context)))

    /** 最近一次 apply 失败后，回滚是否也失败；由 Manager 转成明确的用户提示。 */
    var lastRollbackFailed: Boolean = false
        private set

    fun snapshot(): LocalReadingSnapshot {
        val all = store.snapshot()
        val days = LinkedHashMap<String, Int>()
        val names = LinkedHashSet<String>()
        val legacyNames = LinkedHashSet<String>()
        val legacySeconds = HashMap<String, Int>()
        val booksById = HashMap<String, Int>()
        val titles = HashMap<String, String>()
        val nameToId = HashMap<String, String>()
        val daySeconds = HashMap<Pair<String, String>, Int>()
        val dayProgress = HashMap<Pair<String, String>, Int>()
        val idDaySeconds = HashMap<Pair<String, String>, Int>()
        val idDayProgress = HashMap<Pair<String, String>, Int>()
        for ((key, value) in all) {
            when {
                key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) -> {
                    val date = key.substring(ReadingPreferenceKeys.DAY_PREFIX.length)
                    if (date.isNotEmpty() && value is Int && value >= 0) days[date] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX.length)
                    if (name.isNotEmpty()) {
                        legacyNames.add(name)
                        if (value is Int && value >= 0) legacySeconds[name] = value
                    }
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX.length)
                    if (id.isNotEmpty() && value is Int && value >= 0) booksById[id] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX.length)
                    if (id.isNotEmpty() && value is String && value.isNotBlank()) titles[id] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX.length)
                    if (name.isNotEmpty() && value is String) nameToId[name] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) -> {
                    parseDayBookKey(key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX)?.let { entry ->
                        legacyNames.add(entry.second)
                        if (value is Int && value >= 0) daySeconds[entry] = value
                    }
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    parseDayBookKey(key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX)?.let { entry ->
                        legacyNames.add(entry.second)
                        if (value is Int && value >= 0) dayProgress[entry] = value
                    }
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) -> {
                    val entry = parseDayBookKey(key, ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX)
                    if (entry != null && value is Int && value >= 0) idDaySeconds[entry] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) -> {
                    val entry = parseDayBookKey(key, ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX)
                    if (entry != null && value is Int && value >= 0) idDayProgress[entry] = value
                }
                key.startsWith("ch:") || key.startsWith("of:") || key.startsWith("pc:") ||
                    key.startsWith("ct:") || key.startsWith("t:") || key.startsWith("p:") -> {
                    val name = key.substringAfter(':', "")
                    if (name.isNotEmpty()) names.add(name)
                }
            }
        }
        val usesIds = booksById.isNotEmpty() || idDaySeconds.isNotEmpty() || idDayProgress.isNotEmpty()
        if (usesIds) {
            for (id in booksById.keys + idDaySeconds.keys.map { it.second } + idDayProgress.keys.map { it.second }) {
                val title = titles[id]
                if (title != null) names.add(title)
            }
        } else {
            names.addAll(legacyNames)
        }
        val keys = all.keys
        val books = LinkedHashMap<String, LocalBookSnapshot>()
        for (name in names) {
            val id = nameToId[name]
            // 迁移后旧书名键仍为回滚保留；id 模式导出只认 id 统计，避免同一段
            // 时长又以旧书名出现一次，导致 JSON/CSV 预览与导出重复累计。
            val seconds = if (usesIds) {
                id?.let { booksById[it] } ?: 0
            } else {
                (legacySeconds[name] ?: 0).coerceAtLeast(0)
            }
            val progress = if (ReadingKeys.hasAnyProgress(keys, name)) {
                ReadingBackupProgress(
                    chapter = (all["ch:$name"] as? Int ?: 0).coerceAtLeast(0),
                    offset = (all["of:$name"] as? Int ?: 0).coerceAtLeast(0),
                    percent = (all["pc:$name"] as? Int ?: 0).coerceIn(0, 100),
                    chapterTitle = (all["ct:$name"] as? String).orEmpty(),
                    lastReadAt = (all["t:$name"] as? Long ?: 0L).coerceAtLeast(0L),
                )
            } else {
                null
            }
            books[name] = LocalBookSnapshot(name, progress, seconds, id?.takeIf { usesIds })
        }
        val total = (all[ReadingPreferenceKeys.TOTAL_SECONDS] as? Int ?: 0).coerceAtLeast(0)
        val lastBook = (all[ReadingKeys.LAST_BOOK] as? String)?.takeIf { it.isNotBlank() }
        val active = all[ReadingKeys.READING_ACTIVE] as? Boolean ?: false
        val pending = ReadingBackupValidator.parsePendingList(all[ReadingBackupFormat.PENDING_KEY] as? String)
        val collections = ReadingCollectionsCodec.decode(all[ReadingPreferenceKeys.COLLECTIONS] as? String)
        val dayBooks = if (usesIds) {
            val detailKeys = LinkedHashSet<Pair<String, String>>(idDaySeconds.size + idDayProgress.size)
            detailKeys.addAll(idDaySeconds.keys)
            detailKeys.addAll(idDayProgress.keys)
            detailKeys.map { (date, id) ->
                ReadingBackupDayBook(
                    date = date,
                    name = titles[id] ?: id,
                    seconds = idDaySeconds[date to id] ?: 0,
                    progress = idDayProgress[date to id] ?: 0,
                    bookId = id,
                )
            }.sortedWith(compareBy({ it.date }, { it.name }))
        } else {
            val detailKeys = LinkedHashSet<Pair<String, String>>(daySeconds.size + dayProgress.size)
            detailKeys.addAll(daySeconds.keys)
            detailKeys.addAll(dayProgress.keys)
            detailKeys.map { (date, name) ->
                ReadingBackupDayBook(
                    date = date,
                    name = name,
                    seconds = daySeconds[date to name] ?: 0,
                    progress = dayProgress[date to name] ?: 0,
                )
            }.sortedWith(compareBy({ it.date }, { it.name }))
        }
        val bookList = snapshotBookList(
            books, booksById, idDaySeconds, idDayProgress, titles, nameToId, usesIds,
        )
        return LocalReadingSnapshot(
            days, books, total, lastBook, active, pending, collections, dayBooks, bookList,
        )
    }

    private fun snapshotBookList(
        books: Map<String, LocalBookSnapshot>,
        booksById: Map<String, Int>,
        idDaySeconds: Map<Pair<String, String>, Int>,
        idDayProgress: Map<Pair<String, String>, Int>,
        titles: Map<String, String>,
        nameToId: Map<String, String>,
        usesIds: Boolean,
    ): List<LocalBookSnapshot> {
        if (!usesIds) return books.values.toList()
        val entries = LinkedHashMap<String, LocalBookSnapshot>()
        val ids = LinkedHashSet<String>()
        ids.addAll(booksById.keys)
        ids.addAll(idDaySeconds.keys.map { it.second })
        ids.addAll(idDayProgress.keys.map { it.second })
        for (id in ids) {
            val title = titles[id] ?: id
            val existing = books[title]
            entries[id] = LocalBookSnapshot(title, existing?.progress, booksById[id] ?: 0, id)
        }
        for ((name, book) in books) {
            // id 模式只导出身份统计；旧书名兼容键不再生成额外的幽灵书目。
            val id = nameToId[name] ?: continue
            if (!entries.containsKey(id)) entries[id] = book.copy(bookId = id)
        }
        return entries.values.toList()
    }

    /** 返回 false 表示 commit 失败且已尽力回滚；调用方必须报告失败。 */
    fun apply(plan: ReadingRestorePlan): Boolean {
        lastRollbackFailed = false
        val before = store.snapshot()
        val removals = if (plan.replaceProgress) {
            before.keys.filterTo(LinkedHashSet(), ReadingKeys::isReadingKey)
        } else {
            before.keys.filterTo(LinkedHashSet()) { key ->
                key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) ||
                    key.startsWith(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX) ||
                    key == ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION ||
                    key.startsWith(ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX) ||
                    key == ReadingPreferenceKeys.TOTAL_SECONDS
            }
        }
        val puts = LinkedHashMap<String, Any?>()
        for (day in plan.days) puts["${ReadingPreferenceKeys.DAY_PREFIX}${day.date}"] = day.seconds.coerceAtLeast(0)
        val usesIds = plan.books.any { !it.bookId.isNullOrBlank() } ||
            plan.dayBooks.any { !it.bookId.isNullOrBlank() }
        val targetById = HashMap<String, String>()
        val targetByName = HashMap<String, String>()
        val duplicateNames = plan.books.groupBy { it.name }.filter { it.value.size > 1 }.keys
        for (book in plan.books) {
            val backupId = book.bookId
            if (usesIds && !backupId.isNullOrBlank()) {
                val alias = before[ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + book.name] as? String
                // 同一显示名只能绑定一个本地别名；恢复里带不同 bookId 的同名书必须按
                // 各自身份落盘，不能都折到当前文件上导致两次恢复互相覆盖。
                val target = if (book.name in duplicateNames) backupId else alias ?: backupId
                targetById[backupId] = target
                targetByName[book.name] = target
                puts[ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + target] = book.seconds.coerceAtLeast(0)
                if (book.name in duplicateNames) {
                    puts[ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + target] = book.name
                } else if (target != alias) {
                    puts[ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + book.name] = target
                    puts[ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + target] = book.name
                }
            } else {
                puts[ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + book.name] = book.seconds.coerceAtLeast(0)
            }
        }
        for (detail in plan.dayBooks) {
            val target = detail.bookId?.let { targetById[it] }
                ?: targetByName[detail.name]
            if (target != null) {
                val suffix = "${detail.date}|${target}"
                if (detail.seconds > 0) {
                    puts[ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + suffix] = detail.seconds
                }
                if (detail.progress > 0) {
                    puts[ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + suffix] = detail.progress
                }
            } else {
                val suffix = "${detail.date}|${detail.name}"
                if (detail.seconds > 0) {
                    puts[ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + suffix] = detail.seconds
                }
                if (detail.progress > 0) {
                    puts[ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX + suffix] = detail.progress
                }
            }
        }
        puts[ReadingPreferenceKeys.TOTAL_SECONDS] = plan.totalSeconds.coerceAtLeast(0)

        if (plan.replaceProgress) {
            for (book in plan.progressWrites) {
                val progress = book.progress ?: continue
                puts["ch:${book.name}"] = progress.chapter
                puts["of:${book.name}"] = progress.offset
                puts["pc:${book.name}"] = progress.percent
                puts["ct:${book.name}"] = progress.chapterTitle
                puts["t:${book.name}"] = progress.lastReadAt
            }
            if (plan.pending.isNotEmpty()) {
                puts[ReadingBackupFormat.PENDING_KEY] = ReadingBackupExporter.pendingJsonArray(plan.pending)
            }
            plan.lastBook?.let { puts[ReadingKeys.LAST_BOOK] = it.name }
            puts[ReadingKeys.READING_ACTIVE] = plan.readingActive
            val collections = plan.collections?.let(ReadingCollectionsCodec::encode)
                ?: (before[ReadingPreferenceKeys.COLLECTIONS] as? String)
            if (collections != null) puts[ReadingPreferenceKeys.COLLECTIONS] = collections
        }

        val ok = try {
            store.commit(removals, puts)
        } catch (error: Exception) {
            AppLog.w("Backup", "restore commit failed ${AppLog.errorClass(error)}")
            false
        }
        if (!ok) lastRollbackFailed = !rollback(before)
        return ok
    }

    private fun rollback(before: Map<String, Any?>): Boolean = try {
        val current = store.snapshot()
        val removals = current.keys.filterTo(LinkedHashSet(), ReadingKeys::isReadingKey)
        val puts = before.filterKeys(ReadingKeys::isReadingKey)
        store.commit(removals, puts)
    } catch (error: Exception) {
        AppLog.w("Backup", "restore rollback failed ${AppLog.errorClass(error)}")
        false
    }

    /** 恢复前检查：本地是否存在具有相同文件身份的书籍。 */
    fun pending(): List<ReadingBackupPending> = snapshot().pending

    private fun parseDayBookKey(key: String, prefix: String): Pair<String, String>? {
        if (!key.startsWith(prefix)) return null
        val rest = key.substring(prefix.length)
        val separator = rest.indexOf('|')
        if (separator <= 0 || separator >= rest.length - 1) return null
        return rest.substring(0, separator) to rest.substring(separator + 1)
    }

    companion object {
        fun pendingKey(name: String, size: Long?, fingerprint: String?): String =
            ReadingBackupValidator.pendingKey(name, size, fingerprint)

        fun maxPending(): Int = Limits.MAX_READING_PENDING
    }
}
