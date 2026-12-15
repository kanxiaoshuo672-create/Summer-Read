package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingCollectionsCodec
import com.dsh.watchreader.data.preferences.ReadingPreferenceKeys
import com.dsh.watchreader.data.preferences.SettingsDataStore
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 备份的一致性快照。
 *
 * 调用方已经 checkpoint 并结算完当前阅读会话；这里只读一次 reader 文件快照和
 * 一次书架视图快照，再从同一份内存副本解析五个类别。书籍文件在快照中记录
 * 大小/修改时间/SHA-256，导出前还会再次核对，防止备份到一半被替换。
 */
internal class BackupSnapshotCoordinator(
    private val reader: ReadingKeyValueStore,
    private val shelfView: ReadingKeyValueStore,
    private val files: BookFileAccess,
    private val settings: SettingsDataStore,
) {
    fun snapshot(
        selection: BackupSelection,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        onProgress: BackupProgressListener? = null,
    ): FullBackupSnapshot {
        if (selection.isEmpty) throw ReadingBackupException("请至少选择一个备份类别")
        val readerPrefs = reader.snapshot()
        val shelfPrefs = shelfView.snapshot()
        val stamp = Instant.ofEpochMilli(now).atZone(zone)
        val createdAtText = stamp.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US))
        val names = LinkedHashSet<String>()
        if (selection.contains(BackupCategory.BOOKS)) {
            names.addAll(files.bookFiles().map { it.name })
        }
        if (selection.contains(BackupCategory.BOOKMARKS)) {
            names.addAll(bookmarkNames(readerPrefs))
        }
        if (selection.contains(BackupCategory.READING_PROGRESS)) {
            names.addAll(progressNames(readerPrefs))
        }
        val identities = hashBooks(names, readerPrefs, now, onProgress)
        val allFiles = if (selection.contains(BackupCategory.BOOKS)) files.bookFiles() else emptyList()
        val bookFiles = allFiles.mapNotNull { file ->
            val identity = identities[file.name] ?: return@mapNotNull null
            BackupBookFile(
                name = file.name,
                format = identity.format,
                file = file,
                sizeBytes = identity.sizeBytes,
                modifiedAt = file.lastModified(),
                sha256 = identity.sha256,
                contentFingerprint = identity.contentFingerprint,
            )
        }.sortedBy { it.name }

        val shelf = if (selection.contains(BackupCategory.BOOKS)) {
            buildShelf(bookFiles, readerPrefs, shelfPrefs)
        } else {
            null
        }
        val stats = if (selection.contains(BackupCategory.READING_STATS)) {
            buildStats(readerPrefs, now, zone)
        } else {
            null
        }
        val bookmarks = if (selection.contains(BackupCategory.BOOKMARKS)) {
            buildBookmarks(readerPrefs, identities, now)
        } else {
            null
        }
        val progress = if (selection.contains(BackupCategory.READING_PROGRESS)) {
            buildProgress(readerPrefs, identities, now)
        } else {
            null
        }
        val settingsBackup = if (selection.contains(BackupCategory.SETTINGS)) {
            val values = settings.backupValues(readerPrefs)
            SettingsBackup(values.map { (key, value) ->
                when (value) {
                    is Int -> SettingBackupEntry(key, "int", value)
                    is Long -> SettingBackupEntry(key, "long", value)
                    is Boolean -> SettingBackupEntry(key, "bool", value)
                    else -> SettingBackupEntry(key, "string", value.toString())
                }
            })
        } else {
            null
        }
        return FullBackupSnapshot(
            selection = selection,
            createdAt = now,
            createdAtText = createdAtText,
            timeZone = zone.id,
            readerPrefs = readerPrefs,
            shelfViewPrefs = shelfPrefs,
            shelf = shelf,
            stats = stats,
            bookmarks = bookmarks,
            progress = progress,
            settings = settingsBackup,
            books = bookFiles,
        )
    }

    private fun hashBooks(
        names: Collection<String>,
        prefs: Map<String, Any?>,
        now: Long,
        onProgress: BackupProgressListener?,
    ): Map<String, BackupBookIdentity> {
        val targets = names.mapNotNull { name -> files.bookFile(name)?.let { name to it } }.sortedBy { it.first }
        val totalBytes = targets.sumOf { it.second.length() }
        var doneBytes = 0L
        val result = LinkedHashMap<String, BackupBookIdentity>()
        for ((index, pair) in targets.withIndex()) {
            val (name, file) = pair
            val beforeSize = file.length()
            val beforeModified = file.lastModified()
            onProgress?.invoke(
                BackupProgress(
                    stage = "校验书籍",
                    done = index,
                    total = targets.size,
                    bytesDone = doneBytes,
                    bytesTotal = totalBytes,
                    label = name,
                ),
            )
            val sha = BookDigest.sha256(file) { read ->
                onProgress?.invoke(
                    BackupProgress(
                        stage = "校验书籍",
                        done = index,
                        total = targets.size,
                        bytesDone = doneBytes + read,
                        bytesTotal = totalBytes,
                        label = name,
                    ),
                )
            }
            if (file.length() != beforeSize || file.lastModified() != beforeModified) {
                throw ReadingBackupException("书籍文件在备份过程中发生变化：$name")
            }
            doneBytes += beforeSize
            result[name] = BackupBookIdentity(
                name = name,
                format = bookFormatOf(name),
                sizeBytes = beforeSize,
                sha256 = sha,
                contentFingerprint = BookFingerprint.of(file),
            )
            onProgress?.invoke(
                BackupProgress(
                    stage = "校验书籍",
                    done = index + 1,
                    total = targets.size,
                    bytesDone = doneBytes,
                    bytesTotal = totalBytes,
                    label = name,
                ),
            )
        }
        return result
    }

    private fun buildShelf(
        books: List<BackupBookFile>,
        prefs: Map<String, Any?>,
        shelfPrefs: Map<String, Any?>,
    ): ShelfBackup {
        val names = books.mapTo(LinkedHashSet()) { it.name }
        val collections = ReadingCollectionsCodec.decode(
            prefs[ReadingPreferenceKeys.COLLECTIONS] as? String,
        ).mapNotNull { collection ->
            val members = collection.books.filter { it in names }
            if (members.isEmpty()) null else ReadingCollection(collection.name, members)
        }
        val membership = HashMap<String, String>()
        for (collection in collections) {
            for (book in collection.books) membership.putIfAbsent(book, collection.name)
        }
        val autoIgnored = decodeStringArray(prefs[ReadingPreferenceKeys.AUTO_IGNORE])
            .filter { it in names }
        val order = decodeStringArray(shelfPrefs[ORDER_KEY]).filter { it in names }.distinct()
        return ShelfBackup(
            books = books.map { file ->
                BackupShelfBook(
                    identity = BackupBookIdentity(
                        file.name, file.format, file.sizeBytes, file.sha256, file.contentFingerprint,
                    ),
                    pinned = prefs[ReadingPreferenceKeys.PINNED_PREFIX + file.name] == true,
                    collection = membership[file.name],
                )
            },
            order = order,
            collections = collections,
            autoIgnored = autoIgnored,
        )
    }

    private fun buildStats(
        prefs: Map<String, Any?>,
        now: Long,
        zone: ZoneId,
    ): StatsBackup {
        val total = (prefs[ReadingPreferenceKeys.TOTAL_SECONDS] as? Int)?.coerceAtLeast(0) ?: 0
        val days = LinkedHashMap<String, Int>()
        val legacyBooks = LinkedHashMap<String, Int>()
        val booksById = LinkedHashMap<String, Int>()
        val legacyDays = LinkedHashMap<Pair<String, String>, Int>()
        val legacyProgress = LinkedHashMap<Pair<String, String>, Int>()
        val idDays = LinkedHashMap<Pair<String, String>, Int>()
        val idProgress = LinkedHashMap<Pair<String, String>, Int>()
        val legacyPercent = LinkedHashMap<String, Int>()
        val percentById = LinkedHashMap<String, Int>()
        val titles = LinkedHashMap<String, String>()
        val today = LocalDate.now(zone).plusDays(1)
        for ((key, value) in prefs) {
            when {
                key.startsWith(ReadingPreferenceKeys.DAY_PREFIX) -> {
                    val date = key.substring(ReadingPreferenceKeys.DAY_PREFIX.length)
                    if (value is Int && value >= 0 && validDate(date, today)) days[date] = value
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
                    val pair = parseDayBookKey(key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) ?: continue
                    if (value is Int && value >= 0) legacyDays[pair] = value
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) -> {
                    val pair = parseDayBookKey(key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) ?: continue
                    if (value is Int && value >= 0) legacyProgress[pair] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) -> {
                    val pair = parseDayBookKey(key, ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX) ?: continue
                    if (value is Int && value >= 0) idDays[pair] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) -> {
                    val pair = parseDayBookKey(key, ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX) ?: continue
                    if (value is Int && value >= 0) idProgress[pair] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX.length)
                    if (name.isNotEmpty() && value is Int && value in 0..100) legacyPercent[name] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX.length)
                    if (id.isNotEmpty() && value is Int && value in 0..100) percentById[id] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX.length)
                    if (id.isNotEmpty() && value is String && value.isNotBlank()) titles[id] = value
                }
            }
        }
        if (booksById.isNotEmpty() || idDays.isNotEmpty() || idProgress.isNotEmpty() ||
            percentById.isNotEmpty()
        ) {
            return buildIdStats(prefs, total, days, booksById, idDays, idProgress, percentById, titles, today)
        }
        val detailKeys = LinkedHashSet<Pair<String, String>>()
        detailKeys.addAll(legacyDays.keys)
        detailKeys.addAll(legacyProgress.keys)
        // 极端旧数据可能只有每日明细、没有分书累计键；补 0 保留历史明细。
        for ((date, name) in detailKeys) {
            if (validDate(date, today) && name !in legacyBooks) legacyBooks[name] = 0
        }
        val rawDetails = detailKeys.filter { (date, name) ->
            validDate(date, today) && name in legacyBooks
        }.map { (date, name) ->
            ReadingBackupDayBook(
                date,
                name,
                (legacyDays[date to name] ?: 0).coerceIn(0, Limits.MAX_READING_BACKUP_DAY_SECONDS),
                (legacyProgress[date to name] ?: 0).coerceIn(0, Limits.MAX_READING_BACKUP_DAY_PROGRESS),
            )
        }.sortedWith(compareBy({ it.date }, { it.name }))
        val normalized = ReadingBackupSanitizer.normalize(
            storedTotalSeconds = total,
            days = days,
            bookSeconds = legacyBooks.values.toList(),
            dayBooks = rawDetails,
        )
        return StatsBackup(
            totalSeconds = normalized.totalSeconds,
            days = normalized.days,
            books = legacyBooks.entries.sortedBy { it.key }.map { StatsBookSeconds(it.key, it.value) },
            dayBooks = normalized.dayBooks.sortedWith(compareBy({ it.date }, { it.name })),
            lastPercent = legacyPercent.entries.sortedBy { it.key }.map { StatsLastPercent(it.key, it.value) },
        )
    }

    private fun buildIdStats(
        prefs: Map<String, Any?>,
        total: Int,
        days: Map<String, Int>,
        booksById: MutableMap<String, Int>,
        idDays: Map<Pair<String, String>, Int>,
        idProgress: Map<Pair<String, String>, Int>,
        percentById: Map<String, Int>,
        titles: Map<String, String>,
        today: LocalDate,
    ): StatsBackup {
        val detailKeys = LinkedHashSet<Pair<String, String>>()
        detailKeys.addAll(idDays.keys)
        detailKeys.addAll(idProgress.keys)
        for ((date, id) in detailKeys) {
            if (validDate(date, today) && id !in booksById) booksById[id] = 0
        }
        val rawDetails = detailKeys.filter { (date, id) -> validDate(date, today) && id in booksById }
            .map { (date, id) ->
                ReadingBackupDayBook(
                    date,
                    titles[id] ?: id,
                    (idDays[date to id] ?: 0).coerceIn(0, Limits.MAX_READING_BACKUP_DAY_SECONDS),
                    (idProgress[date to id] ?: 0).coerceIn(0, Limits.MAX_READING_BACKUP_DAY_PROGRESS),
                    id,
                )
            }.sortedWith(compareBy({ it.date }, { it.bookId.orEmpty() }))
        val normalized = ReadingBackupSanitizer.normalize(
            storedTotalSeconds = total,
            days = days,
            bookSeconds = booksById.values.toList(),
            dayBooks = rawDetails,
        )
        return StatsBackup(
            totalSeconds = normalized.totalSeconds,
            days = normalized.days,
            books = booksById.entries.sortedBy { it.key }.map {
                StatsBookSeconds(titles[it.key] ?: it.key, it.value, it.key)
            },
            dayBooks = normalized.dayBooks.sortedWith(compareBy({ it.date }, { it.bookId.orEmpty() })),
            lastPercent = percentById.entries.sortedBy { it.key }.map {
                StatsLastPercent(titles[it.key] ?: it.key, it.value, it.key)
            },
        )
    }

    private fun buildBookmarks(
        prefs: Map<String, Any?>,
        identities: Map<String, BackupBookIdentity>,
        now: Long,
    ): BookmarksBackup {
        val books = ArrayList<BookmarkBookBackup>()
        val pending = ArrayList<BookmarkPendingBackup>()
        for ((key, value) in prefs.entries.sortedBy { it.key }) {
            if (!key.startsWith(ReadingPreferenceKeys.BOOKMARK_PREFIX)) continue
            val name = key.substring(ReadingPreferenceKeys.BOOKMARK_PREFIX.length)
            if (name.isEmpty() || value !is String) continue
            val list = decodeBookmarks(value)
            if (list.isEmpty()) continue
            val identity = identities[name]
            if (identity != null) {
                books.add(BookmarkBookBackup(identity, list))
            } else {
                pending.add(
                    BookmarkPendingBackup(
                        identity = BackupBookIdentity(name, bookFormatOf(name), 0L, "", null),
                        reason = PendingReason.MISSING,
                        bookmarks = list,
                        backupId = null,
                        importedAt = now,
                    ),
                )
            }
        }
        val storedPending = prefs[ReadingPreferenceKeys.BOOKMARK_PENDING] as? String
        if (!storedPending.isNullOrBlank()) {
            try {
                val wrapper = org.json.JSONObject().put("pending", JSONArray(storedPending))
                pending.addAll(FullBackupCodec.parseBookmarks(wrapper.toString()).pending)
            } catch (_: Exception) {
                // 本地待匹配数据损坏时不能拖垮整份备份。
            }
        }
        val uniquePending = LinkedHashMap<String, BookmarkPendingBackup>()
        for (item in pending) uniquePending.putIfAbsent(item.identity.name, item)
        return BookmarksBackup(books, uniquePending.values.toList())
    }

    private fun buildProgress(
        prefs: Map<String, Any?>,
        identities: Map<String, BackupBookIdentity>,
        now: Long,
    ): ProgressBackup {
        val books = ArrayList<ProgressBookBackup>()
        val pending = ArrayList<ReadingBackupPending>()
        val names = progressNames(prefs).sorted()
        for (name in names) {
            val progress = progressOf(prefs, name) ?: continue
            val identity = identities[name]
            if (identity != null) {
                books.add(ProgressBookBackup(identity, progress))
            } else {
                pending.add(
                    ReadingBackupPending(
                        name = name,
                        format = null,
                        sizeBytes = null,
                        contentFingerprint = null,
                        progress = progress,
                        reason = PendingReason.MISSING,
                        backupId = null,
                        importedAt = now,
                    ),
                )
            }
        }
        val lastBook = (prefs[ReadingPreferenceKeys.LAST_BOOK] as? String)?.takeIf { it.isNotBlank() }
        var lastBookName: String? = null
        var lastProgress: ReadingBackupProgress? = null
        if (lastBook != null && identities.containsKey(lastBook)) {
            lastBookName = lastBook
            lastProgress = progressOf(prefs, lastBook) ?: ReadingBackupProgress(0, 0, 0, "", 0L)
            if (books.none { it.identity.name == lastBook }) {
                books.add(ProgressBookBackup(identities.getValue(lastBook), lastProgress))
            }
        }
        val storedPending = ReadingBackupValidator.parsePendingList(
            prefs[ReadingPreferenceKeys.READING_PENDING] as? String,
            now,
        )
        pending.addAll(storedPending)
        val unique = LinkedHashMap<String, ReadingBackupPending>()
        for (item in pending) {
            unique.putIfAbsent(
                ReadingBackupValidator.pendingKey(item.name, item.sizeBytes, item.contentFingerprint),
                item,
            )
        }
        return ProgressBackup(
            books = books,
            lastBookName = lastBookName,
            lastBookProgress = lastProgress,
            readingActive = lastBookName != null &&
                (prefs[ReadingPreferenceKeys.READING_ACTIVE] as? Boolean == true),
            pending = unique.values.toList(),
        )
    }

    private fun progressOf(prefs: Map<String, Any?>, name: String): ReadingBackupProgress? {
        val has = prefs.containsKey("ch:$name") || prefs.containsKey("of:$name") ||
            prefs.containsKey("pc:$name") || prefs.containsKey("ct:$name") ||
            prefs.containsKey("t:$name") || prefs.containsKey("p:$name")
        if (!has) return null
        return ReadingBackupProgress(
            chapter = (prefs["ch:$name"] as? Int)?.coerceAtLeast(0) ?: 0,
            offset = (prefs["of:$name"] as? Int)?.coerceAtLeast(0) ?: 0,
            percent = (prefs["pc:$name"] as? Int)?.coerceIn(0, 100) ?: 0,
            chapterTitle = (prefs["ct:$name"] as? String).orEmpty().take(Limits.MAX_READING_CHAPTER_TITLE),
            lastReadAt = (prefs["t:$name"] as? Long)?.coerceAtLeast(0L)?.coerceAtMost(System.currentTimeMillis()) ?: 0L,
        )
    }

    private fun progressNames(prefs: Map<String, Any?>): Set<String> {
        val names = LinkedHashSet<String>()
        for (key in prefs.keys) {
            if (key.startsWith("ch:") || key.startsWith("of:") || key.startsWith("pc:") ||
                key.startsWith("ct:") || key.startsWith("t:") || key.startsWith("p:")
            ) {
                val name = key.substringAfter(':', "")
                if (name.isNotEmpty() && supportedName(name)) names.add(name)
            }
        }
        (prefs[ReadingPreferenceKeys.LAST_BOOK] as? String)?.takeIf { it.isNotBlank() }?.let { names.add(it) }
        return names
    }

    private fun bookmarkNames(prefs: Map<String, Any?>): Set<String> {
        val names = LinkedHashSet<String>()
        for (key in prefs.keys) {
            if (key.startsWith(ReadingPreferenceKeys.BOOKMARK_PREFIX)) {
                val name = key.substring(ReadingPreferenceKeys.BOOKMARK_PREFIX.length)
                if (name.isNotEmpty() && supportedName(name)) names.add(name)
            }
        }
        return names
    }

    private fun decodeBookmarks(raw: String): List<Bookmark> {
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<Bookmark>(array.length())
            for (index in 0 until minOf(array.length(), Limits.MAX_BOOKMARKS)) {
                val item = array.optJSONObject(index) ?: continue
                val chapter = item.optInt("ch", -1)
                val offset = item.optInt("of", -1)
                if (chapter < 0 || offset < 0) continue
                result.add(
                    Bookmark(
                        chapter,
                        offset,
                        item.optInt("pc", 0),
                        item.optString("ti", "").take(Limits.MAX_BOOKMARK_TITLE),
                        item.optString("sn", "").take(Limits.MAX_BOOKMARK_SNIPPET),
                        item.optLong("at", 0L),
                    ),
                )
            }
            result.sortedWith(compareBy({ it.chapter }, { it.offset }, { it.createdAt }))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun decodeStringArray(value: Any?): List<String> {
        val raw = value as? String ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until minOf(array.length(), Limits.MAX_COLLECTION_BOOKS))
                .mapNotNull { array.opt(it) as? String }
                .filter { it.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun supportedName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".txt") || lower.endsWith(".epub")
    }

    private fun parseDayBookKey(key: String, prefix: String): Pair<String, String>? {
        val rest = key.substring(prefix.length)
        val separator = rest.indexOf('|')
        if (separator <= 0 || separator >= rest.length - 1) return null
        return rest.substring(0, separator) to rest.substring(separator + 1)
    }

    private fun validDate(raw: String, today: LocalDate): Boolean = try {
        val date = LocalDate.parse(raw)
        !date.isBefore(LocalDate.of(2000, 1, 1)) && !date.isAfter(today)
    } catch (_: Exception) {
        false
    }

    companion object {
        private const val ORDER_KEY = "library_view_custom_order"
    }
}
