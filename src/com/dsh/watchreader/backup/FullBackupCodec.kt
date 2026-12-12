package com.dsh.watchreader.backup

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Limits
import com.dsh.watchreader.data.preferences.ReadingCollection
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.text.Normalizer
import java.util.Locale

/** 新格式 JSON 的严格编解码；所有字段都在这里校验，写入端和读取端共用。 */
internal object FullBackupCodec {
    private val SHA = Regex("[0-9a-f]{64}")
    private val BACKUP_ID = Regex("[A-Za-z0-9._-]{1,64}")
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE
    private val MIN_DATE: LocalDate = LocalDate.of(2000, 1, 1)
    private const val CLOCK_SKEW_MS = 5 * 60 * 1000L
    private const val CLOCK_SKEW_DAYS = 1L

    // ---------------------------------------------------------------- manifest

    fun encodeManifest(manifest: FullBackupManifest): String = JSONObject().apply {
        put("app", FullBackupFormat.APP_NAME)
        put("format", FullBackupFormat.ID)
        put("formatVersion", manifest.formatVersion)
        put("backupId", manifest.backupId)
        put("createdAt", manifest.createdAt)
        put("createdAtText", manifest.createdAtText)
        put("timeZone", manifest.timeZone)
        put("appVersion", manifest.appVersion)
        put("platform", manifest.platform)
        put("categories", JSONArray(manifest.categories.map { it.wire }))
        put("counts", JSONObject().apply {
            for ((category, count) in manifest.counts) put(category.wire, count)
        })
        put("bookBytes", manifest.bookBytes)
        put("files", JSONArray().apply {
            for (file in manifest.files) put(encodeManifestFile(file))
        })
    }.toString(2)

    fun parseManifest(text: String, nowMs: Long = System.currentTimeMillis()): FullBackupManifest {
        val root = parseObject(text)
        val app = requireString(root, "app", "应用名", 64)
        if (app != FullBackupFormat.APP_NAME) throw BackupFormatException("不是 Summer Read 的完整备份")
        val format = requireString(root, "format", "备份格式", 64)
        if (format != FullBackupFormat.ID) throw BackupFormatException("不是 Summer Read 完整备份格式")
        val version = requireInt(root, "formatVersion", 1, Int.MAX_VALUE, "备份格式版本")
        if (!BackupCompatibility.supportsFullVersion(version)) {
            throw BackupFormatException("不支持的全量备份格式版本 $version，请升级 Summer Read")
        }
        val backupId = requireString(root, "backupId", "备份 ID", 64)
        if (!BACKUP_ID.matches(backupId)) throw BackupFormatException("备份 ID 无效")
        val createdAt = requireLong(root, "createdAt", 946684800000L, nowMs + CLOCK_SKEW_MS, "备份时间")
        val createdAtText = optionalString(root, "createdAtText", "备份时间文本", 64).orEmpty()
        val timeZone = requireString(root, "timeZone", "时区", 64).also {
            try {
                ZoneId.of(it)
            } catch (_: Exception) {
                throw BackupFormatException("备份时区无效")
            }
        }
        val appVersion = optionalString(root, "appVersion", "应用版本", 64).orEmpty()
        val platform = optionalString(root, "platform", "平台", 32).orEmpty()
        val categoriesArray = requireArray(root, "categories", BackupCategory.entries.size, "数据类别")
        val categories = ArrayList<BackupCategory>(categoriesArray.length())
        for (index in 0 until categoriesArray.length()) {
            val raw = categoriesArray.opt(index)
            if (raw !is String) throw BackupFormatException("数据类别第 ${index + 1} 项不是文本")
            val category = BackupCategory.fromWire(raw)
                ?: throw BackupFormatException("未知数据类别：$raw")
            if (category in categories) throw BackupFormatException("数据类别重复：${category.wire}")
            categories.add(category)
        }
        if (categories.isEmpty()) throw BackupFormatException("备份没有包含任何数据类别")

        val countsObject = root.optJSONObject("counts") ?: JSONObject()
        val counts = LinkedHashMap<BackupCategory, Int>()
        for (category in categories) {
            val value = countsObject.opt(category.wire)
            if (value == null) {
                counts[category] = 0
            } else {
                val count = integral(value) ?: throw BackupFormatException("${category.wire} 数量不是整数")
                if (count < 0 || count > Int.MAX_VALUE) throw BackupFormatException("${category.wire} 数量超出范围")
                counts[category] = count.toInt()
            }
        }
        val bookBytes = optionalLong(root, "bookBytes", 0L, Limits.MAX_FULL_BACKUP_TOTAL_BYTES, "书籍总大小") ?: 0L
        val filesArray = requireArray(root, "files", Limits.MAX_FULL_BACKUP_ENTRIES, "文件清单")
        val files = ArrayList<BackupManifestFile>(filesArray.length())
        val paths = HashSet<String>()
        val bookNames = HashSet<String>()
        for (index in 0 until filesArray.length()) {
            val item = filesArray.optJSONObject(index)
                ?: throw BackupFormatException("文件清单第 ${index + 1} 项不是对象")
            val file = parseManifestFile(item, categories)
            if (!paths.add(file.path)) throw BackupFormatException("文件清单有重复路径：${file.path}")
            file.bookName?.let { name ->
                // 大小写不敏感的文件系统（部分外置存储/FUSE）会把 A.txt 与 a.txt
                // 映射到同一个文件；备份里同时出现会在恢复时静默覆盖。
                if (!bookNames.add(name.lowercase(Locale.ROOT))) {
                    throw BackupFormatException("文件清单有重名书籍：$name")
                }
            }
            files.add(file)
        }
        return FullBackupManifest(
            formatVersion = version,
            backupId = backupId,
            createdAt = createdAt,
            createdAtText = createdAtText,
            timeZone = timeZone,
            appVersion = appVersion,
            platform = platform,
            categories = categories,
            counts = counts,
            files = files,
            bookBytes = bookBytes,
        )
    }

    private fun encodeManifestFile(file: BackupManifestFile): JSONObject = JSONObject().apply {
        put("path", file.path)
        put("size", file.size)
        put("sha256", file.sha256)
        put("category", file.category.wire)
        file.bookName?.let { put("bookName", it) }
        file.bookFormat?.let { put("bookFormat", it) }
    }

    private fun parseManifestFile(
        item: JSONObject,
        categories: List<BackupCategory>,
    ): BackupManifestFile {
        val path = requireString(item, "path", "文件路径", 1024)
        if (!safePath(path)) throw BackupFormatException("备份包含非法 ZIP 路径：$path")
        val categoryRaw = requireString(item, "category", "文件类别", 32)
        val category = BackupCategory.fromWire(categoryRaw)
            ?: throw BackupFormatException("文件类别无效：$categoryRaw")
        if (category !in categories) throw BackupFormatException("文件类别未在 categories 中声明：$categoryRaw")
        val size = requireLong(item, "size", 0L, Limits.MAX_FULL_BACKUP_ENTRY_BYTES, "文件大小")
        val sha = requireString(item, "sha256", "文件 SHA-256", 64).lowercase(Locale.ROOT)
        if (!SHA.matches(sha)) throw BackupFormatException("文件 SHA-256 无效：$path")
        val bookName = optionalString(item, "bookName", "书名", Limits.MAX_READING_BOOK_NAME)
        val bookFormat = optionalString(item, "bookFormat", "书籍格式", 16)
        if (bookName != null) {
            validateBookName(bookName, "备份书籍")
            if (bookFormat == null) throw BackupFormatException("书籍文件缺少格式")
            validateFormat(bookFormat)
            if (path != FullBackupFormat.BOOKS_DIR + bookName) {
                throw BackupFormatException("书籍路径与书名不一致：$path")
            }
            if (category != BackupCategory.BOOKS) throw BackupFormatException("书籍文件必须属于书架类别")
        } else {
            if (path != category.dataPath) throw BackupFormatException("数据文件路径不符合约定：$path")
            if (path.startsWith(FullBackupFormat.BOOKS_DIR)) throw BackupFormatException("书籍文件缺少 bookName")
        }
        return BackupManifestFile(path, size, sha, category, bookName, bookFormat)
    }

    // ------------------------------------------------------------------ shelf

    fun encodeShelf(shelf: ShelfBackup): String = JSONObject().apply {
        put("books", JSONArray().apply {
            for (book in shelf.books) {
                put(JSONObject().apply {
                    put("identity", encodeIdentity(book.identity))
                    put("pinned", book.pinned)
                    book.collection?.let { put("collection", it) }
                })
            }
        })
        put("order", JSONArray(shelf.order))
        put("collections", JSONArray().apply {
            for (collection in shelf.collections) {
                put(JSONObject().put("name", collection.name).put("books", JSONArray(collection.books)))
            }
        })
        put("autoIgnored", JSONArray(shelf.autoIgnored))
    }.toString(2)

    fun parseShelf(text: String): ShelfBackup {
        val root = parseObject(text)
        val booksArray = requireArray(root, "books", Limits.MAX_READING_BACKUP_BOOKS, "书架书籍")
        val books = ArrayList<BackupShelfBook>(booksArray.length())
        val names = HashSet<String>()
        for (index in 0 until booksArray.length()) {
            val item = booksArray.optJSONObject(index)
                ?: throw BackupFormatException("书架第 ${index + 1} 项不是对象")
            val identity = parseIdentity(item.optJSONObject("identity") ?: item, "书架书籍")
            if (!names.add(identity.name)) throw BackupFormatException("书架书籍重复：${identity.name}")
            val pinned = optionalBool(item, "pinned", "置顶状态") ?: false
            val collection = optionalString(item, "collection", "合集名", Limits.MAX_COLLECTION_NAME * 2)
                ?.let { com.dsh.watchreader.data.preferences.ReadingCollectionsCodec.normalizeName(it) }
            books.add(BackupShelfBook(identity, pinned, collection))
        }
        val orderArray = requireArray(root, "order", Limits.MAX_READING_BACKUP_BOOKS, "书架顺序")
        val order = ArrayList<String>(orderArray.length())
        for (index in 0 until orderArray.length()) {
            val raw = orderArray.opt(index)
            if (raw !is String) throw BackupFormatException("书架顺序第 ${index + 1} 项不是文本")
            validateBookName(raw, "书架顺序")
            if (raw !in names) throw BackupFormatException("书架顺序引用了不存在的书籍：$raw")
            if (raw in order) throw BackupFormatException("书架顺序重复：$raw")
            order.add(raw)
        }
        val collectionsArray = optionalArray(root, "collections", Limits.MAX_COLLECTIONS, "合集")
        val collections = ArrayList<ReadingCollection>()
        if (collectionsArray != null) {
            val seen = HashSet<String>()
            for (index in 0 until collectionsArray.length()) {
                val item = collectionsArray.optJSONObject(index)
                    ?: throw BackupFormatException("合集第 ${index + 1} 项不是对象")
                val name = com.dsh.watchreader.data.preferences.ReadingCollectionsCodec.normalizeName(
                    requireString(item, "name", "合集名", Limits.MAX_COLLECTION_NAME * 2),
                ) ?: throw BackupFormatException("合集名无效")
                val listArray = requireArray(item, "books", Limits.MAX_COLLECTION_BOOKS, "合集书籍")
                val members = ArrayList<String>()
                for (bookIndex in 0 until listArray.length()) {
                    val raw = listArray.opt(bookIndex)
                    if (raw !is String) throw BackupFormatException("合集“$name”的书籍项不是文本")
                    validateBookName(raw, "合集书籍")
                    if (raw !in names) throw BackupFormatException("合集“$name”引用了不存在的书籍：$raw")
                    if (raw !in members) members.add(raw)
                }
                if (members.isEmpty()) continue
                if (!seen.add(name.lowercase(Locale.ROOT))) throw BackupFormatException("合集重复：$name")
                collections.add(ReadingCollection(name, members))
            }
        }
        val ignoredArray = optionalArray(root, "autoIgnored", Limits.MAX_COLLECTION_BOOKS, "自动合并豁免")
        val ignored = ArrayList<String>()
        if (ignoredArray != null) {
            for (index in 0 until ignoredArray.length()) {
                val raw = ignoredArray.opt(index)
                if (raw !is String) throw BackupFormatException("自动合并豁免第 ${index + 1} 项不是文本")
                validateBookName(raw, "自动合并豁免")
                if (raw !in names) throw BackupFormatException("自动合并豁免引用了不存在的书籍：$raw")
                if (raw !in ignored) ignored.add(raw)
            }
        }
        return ShelfBackup(books, order, collections, ignored)
    }

    // ------------------------------------------------------------------ stats

    fun encodeStats(stats: StatsBackup): String = JSONObject().apply {
        put("totalSeconds", stats.totalSeconds)
        put("days", JSONArray().apply {
            for (day in stats.days) put(JSONObject().put("date", day.date).put("seconds", day.seconds))
        })
        put("books", JSONArray().apply {
            for (book in stats.books) put(JSONObject().put("name", book.name).put("seconds", book.seconds))
        })
        put("dayBooks", JSONArray().apply {
            for (detail in stats.dayBooks) {
                put(JSONObject().put("date", detail.date).put("name", detail.name)
                    .put("seconds", detail.seconds).put("progress", detail.progress))
            }
        })
        put("lastPercent", JSONArray().apply {
            for (item in stats.lastPercent) put(JSONObject().put("name", item.name).put("percent", item.percent))
        })
    }.toString(2)

    fun parseStats(
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): StatsBackup {
        val root = parseObject(text)
        val total = requireInt(root, "totalSeconds", 0, Int.MAX_VALUE, "累计阅读时长")
        val today = LocalDate.now(zone).plusDays(CLOCK_SKEW_DAYS)
        val daysArray = requireArray(root, "days", Limits.MAX_READING_BACKUP_DAYS, "每日统计")
        val days = ArrayList<ReadingBackupDay>(daysArray.length())
        val seenDates = HashSet<String>()
        for (index in 0 until daysArray.length()) {
            val item = daysArray.optJSONObject(index)
                ?: throw BackupFormatException("每日统计第 ${index + 1} 项不是对象")
            val date = parseDate(requireString(item, "date", "日期", 10), today, "每日统计")
            if (!seenDates.add(date)) throw BackupFormatException("每日统计日期重复：$date")
            val seconds = requireInt(item, "seconds", 0, Limits.MAX_READING_BACKUP_DAY_SECONDS, "每日时长")
            days.add(ReadingBackupDay(date, seconds))
        }
        val booksArray = requireArray(root, "books", Limits.MAX_READING_BACKUP_BOOKS, "书籍时长")
        val books = ArrayList<StatsBookSeconds>(booksArray.length())
        val names = HashSet<String>()
        for (index in 0 until booksArray.length()) {
            val item = booksArray.optJSONObject(index)
                ?: throw BackupFormatException("书籍时长第 ${index + 1} 项不是对象")
            val name = requireString(item, "name", "书名", Limits.MAX_READING_BOOK_NAME)
            validateBookName(name, "书籍时长")
            if (!names.add(name)) throw BackupFormatException("书籍时长重复：$name")
            val seconds = requireInt(item, "seconds", 0, Int.MAX_VALUE, "书籍时长")
            books.add(StatsBookSeconds(name, seconds))
        }
        val dayBooksArray = optionalArray(root, "dayBooks", Limits.MAX_READING_BACKUP_DAY_BOOKS, "每日明细")
        val dayBooks = ArrayList<ReadingBackupDayBook>()
        if (dayBooksArray != null) {
            val seen = HashSet<String>()
            for (index in 0 until dayBooksArray.length()) {
                val item = dayBooksArray.optJSONObject(index)
                    ?: throw BackupFormatException("每日明细第 ${index + 1} 项不是对象")
                val date = parseDate(requireString(item, "date", "每日明细日期", 10), today, "每日明细")
                val name = requireString(item, "name", "每日明细书名", Limits.MAX_READING_BOOK_NAME)
                validateBookName(name, "每日明细")
                if (name !in names) throw BackupFormatException("每日明细引用了不存在的书籍：$name")
                if (!seen.add("$date|$name")) throw BackupFormatException("每日明细重复：$date / $name")
                val seconds = requireInt(
                    item, "seconds", 0, Limits.MAX_READING_BACKUP_DAY_SECONDS, "每日明细时长",
                )
                val progress = requireInt(
                    item, "progress", 0, Limits.MAX_READING_BACKUP_DAY_PROGRESS, "每日明细进度",
                )
                dayBooks.add(ReadingBackupDayBook(date, name, seconds, progress))
            }
        }
        val lastPercentArray = optionalArray(root, "lastPercent", Limits.MAX_READING_BACKUP_BOOKS, "进度基线")
        val lastPercent = ArrayList<StatsLastPercent>()
        if (lastPercentArray != null) {
            val seen = HashSet<String>()
            for (index in 0 until lastPercentArray.length()) {
                val item = lastPercentArray.optJSONObject(index)
                    ?: throw BackupFormatException("进度基线第 ${index + 1} 项不是对象")
                val name = requireString(item, "name", "进度基线书名", Limits.MAX_READING_BOOK_NAME)
                validateBookName(name, "进度基线")
                if (!seen.add(name)) throw BackupFormatException("进度基线重复：$name")
                val percent = requireInt(item, "percent", 0, 100, "进度基线百分比")
                lastPercent.add(StatsLastPercent(name, percent))
            }
        }
        val bookSum = books.sumOf { it.seconds.toLong() }
        if (bookSum > total.toLong()) throw BackupFormatException("总阅读时长小于书籍时长之和")
        if (days.sumOf { it.seconds.toLong() } > total.toLong()) {
            throw BackupFormatException("每日阅读时长之和超过累计时长")
        }
        val dayTotals = days.associate { it.date to it.seconds }
        val detailSums = HashMap<String, Long>()
        for (detail in dayBooks) {
            detailSums[detail.date] = (detailSums[detail.date] ?: 0L) + detail.seconds
        }
        for ((date, sum) in detailSums) {
            if (sum > (dayTotals[date] ?: 0)) {
                throw BackupFormatException("每日明细时长超过当天总时长：$date")
            }
        }
        return StatsBackup(total, days.sortedBy { it.date }, books.sortedBy { it.name },
            dayBooks.sortedWith(compareBy({ it.date }, { it.name })), lastPercent.sortedBy { it.name })
    }

    // --------------------------------------------------------------- bookmarks

    fun encodeBookmarks(bookmarks: BookmarksBackup): String = JSONObject().apply {
        put("books", JSONArray().apply {
            for (book in bookmarks.books) {
                put(JSONObject().apply {
                    put("identity", encodeIdentity(book.identity))
                    put("bookmarks", JSONArray().apply { for (item in book.bookmarks) put(encodeBookmark(item)) })
                })
            }
        })
        put("pending", JSONArray().apply {
            for (pending in bookmarks.pending) {
                put(JSONObject().apply {
                    put("identity", encodeIdentity(pending.identity))
                    put("reason", pending.reason.wireName())
                    put("bookmarks", JSONArray().apply {
                        for (item in pending.bookmarks) put(encodeBookmark(item))
                    })
                    pending.backupId?.let { put("backupId", it) }
                    put("importedAt", pending.importedAt)
                })
            }
        })
    }.toString(2)

    fun parseBookmarks(text: String): BookmarksBackup {
        val root = parseObject(text)
        val booksArray = optionalArray(root, "books", Limits.MAX_READING_BACKUP_BOOKS, "书签书籍")
        val books = ArrayList<BookmarkBookBackup>()
        if (booksArray != null) {
            val seen = HashSet<String>()
            for (index in 0 until booksArray.length()) {
                val item = booksArray.optJSONObject(index)
                    ?: throw BackupFormatException("书签书籍第 ${index + 1} 项不是对象")
                val identity = parseIdentity(item.optJSONObject("identity") ?: item, "书签书籍")
                if (!seen.add(identity.name)) throw BackupFormatException("书签书籍重复：${identity.name}")
                val list = parseBookmarkArray(item, "书签书籍“${identity.name}”")
                if (list.isNotEmpty()) books.add(BookmarkBookBackup(identity, list))
            }
        }
        val pendingArray = optionalArray(
            root, "pending", Limits.MAX_BOOKMARK_PENDING_BOOKS, "书签待匹配",
        )
        val pending = ArrayList<BookmarkPendingBackup>()
        if (pendingArray != null) {
            val seen = HashSet<String>()
            for (index in 0 until pendingArray.length()) {
                val item = pendingArray.optJSONObject(index)
                    ?: throw BackupFormatException("书签待匹配第 ${index + 1} 项不是对象")
                val identity = parseIdentity(item.optJSONObject("identity") ?: item, "书签待匹配", allowEmptySha = true)
                if (!seen.add(identity.name)) throw BackupFormatException("书签待匹配书籍重复：${identity.name}")
                val reason = when (requireString(item, "reason", "待匹配原因", 32)) {
                    "missing" -> PendingReason.MISSING
                    "mismatch" -> PendingReason.MISMATCH
                    else -> PendingReason.INVALID
                }
                val list = parseBookmarkArray(item, "书签待匹配“${identity.name}”")
                val backupId = optionalString(item, "backupId", "备份 ID", 64)
                if (backupId != null && !BACKUP_ID.matches(backupId)) {
                    throw BackupFormatException("书签待匹配中的备份 ID 无效")
                }
                val importedAt = optionalLong(item, "importedAt", 0L, Long.MAX_VALUE, "恢复时间") ?: 0L
                pending.add(BookmarkPendingBackup(identity, reason, list, backupId, importedAt))
            }
        }
        return BookmarksBackup(books, pending)
    }

    /** 书签待匹配数据的持久化格式；与备份里的 pending 数组一致。 */
    fun encodeBookmarkPending(list: List<BookmarkPendingBackup>): String = JSONArray().also { array ->
        for (pending in list) {
            array.put(JSONObject().apply {
                put("identity", encodeIdentity(pending.identity))
                put("reason", pending.reason.wireName())
                put("bookmarks", JSONArray().apply {
                    for (item in pending.bookmarks) put(encodeBookmark(item))
                })
                pending.backupId?.let { put("backupId", it) }
                put("importedAt", pending.importedAt)
            })
        }
    }.toString()

    private fun encodeBookmark(bookmark: Bookmark): JSONObject = JSONObject()
        .put("ch", bookmark.chapter)
        .put("of", bookmark.offset)
        .put("pc", bookmark.percent)
        .put("ti", bookmark.title)
        .put("sn", bookmark.snippet)
        .put("at", bookmark.createdAt)

    private fun parseBookmarkArray(item: JSONObject, label: String): List<Bookmark> {
        val array = optionalArray(item, "bookmarks", Limits.MAX_BOOKMARKS, "$label 书签")
            ?: return emptyList()
        val result = ArrayList<Bookmark>(array.length())
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index)
                ?: throw BackupFormatException("$label 第 ${index + 1} 个书签不是对象")
            val chapter = requireInt(entry, "ch", 0, Limits.MAX_READING_CHAPTER_INDEX, "$label 章节")
            val offset = requireInt(entry, "of", 0, Limits.MAX_READING_CHAPTER_OFFSET, "$label 偏移")
            val percent = requireInt(entry, "pc", 0, 100, "$label 百分比")
            val title = optionalString(entry, "ti", "$label 标题", Limits.MAX_BOOKMARK_TITLE).orEmpty()
            val snippet = optionalString(entry, "sn", "$label 摘录", Limits.MAX_BOOKMARK_SNIPPET).orEmpty()
            val createdAt = optionalLong(entry, "at", 0L, Long.MAX_VALUE, "$label 创建时间") ?: 0L
            result.add(Bookmark(chapter, offset, percent, title, snippet, createdAt))
        }
        return result.sortedWith(compareBy({ it.chapter }, { it.offset }, { it.createdAt }))
    }

    // ---------------------------------------------------------------- progress

    fun encodeProgress(progress: ProgressBackup): String = JSONObject().apply {
        put("books", JSONArray().apply {
            for (book in progress.books) {
                put(JSONObject().apply {
                    put("identity", encodeIdentity(book.identity))
                    put("progress", encodeReadingProgress(book.progress))
                })
            }
        })
        put("readingActive", progress.readingActive)
        progress.lastBookName?.let { put("lastBook", it) }
        progress.lastBookProgress?.let { put("lastBookProgress", encodeReadingProgress(it)) }
        put("pending", JSONArray().apply {
            for (item in progress.pending) put(encodePendingProgress(item))
        })
    }.toString(2)

    fun parseProgress(text: String, nowMs: Long = System.currentTimeMillis()): ProgressBackup {
        val root = parseObject(text)
        val booksArray = optionalArray(root, "books", Limits.MAX_READING_BACKUP_BOOKS, "阅读进度")
        val books = ArrayList<ProgressBookBackup>()
        if (booksArray != null) {
            val seen = HashSet<String>()
            for (index in 0 until booksArray.length()) {
                val item = booksArray.optJSONObject(index)
                    ?: throw BackupFormatException("阅读进度第 ${index + 1} 项不是对象")
                val identity = parseIdentity(item.optJSONObject("identity") ?: item, "阅读进度")
                if (!seen.add(identity.name)) throw BackupFormatException("阅读进度书籍重复：${identity.name}")
                val progress = parseReadingProgress(item.optJSONObject("progress"), nowMs, "阅读进度“${identity.name}”")
                    ?: throw BackupFormatException("阅读进度“${identity.name}”缺少位置")
                books.add(ProgressBookBackup(identity, progress))
            }
        }
        val lastBook = optionalString(root, "lastBook", "最近阅读书籍", Limits.MAX_READING_BOOK_NAME)
        if (lastBook != null) validateBookName(lastBook, "最近阅读书籍")
        val lastProgress = parseReadingProgress(
            root.optJSONObject("lastBookProgress"), nowMs, "最近阅读进度",
        )
        if (lastBook != null && books.none { it.identity.name == lastBook }) {
            // 允许最近阅读书没有单独进度（例如刚打开未保存），但不能引用完全未知的书。
            throw BackupFormatException("最近阅读书籍不在进度列表中")
        }
        val active = optionalBool(root, "readingActive", "阅读会话状态") ?: false
        val pendingArray = optionalArray(root, "pending", Limits.MAX_READING_PENDING, "待匹配进度")
        val pending = ArrayList<ReadingBackupPending>()
        if (pendingArray != null) {
            for (index in 0 until pendingArray.length()) {
                val item = pendingArray.optJSONObject(index)
                    ?: throw BackupFormatException("待匹配进度第 ${index + 1} 项不是对象")
                pending.add(parsePendingProgress(item, nowMs))
            }
        }
        return ProgressBackup(books.sortedBy { it.identity.name }, lastBook, lastProgress, active, pending)
    }

    private fun encodeReadingProgress(progress: ReadingBackupProgress): JSONObject = JSONObject()
        .put("chapter", progress.chapter)
        .put("offset", progress.offset)
        .put("percent", progress.percent)
        .put("chapterTitle", progress.chapterTitle)
        .put("lastReadAt", progress.lastReadAt)

    private fun parseReadingProgress(
        value: JSONObject?,
        nowMs: Long,
        label: String,
    ): ReadingBackupProgress? {
        if (value == null) return null
        val chapter = requireInt(value, "chapter", 0, Limits.MAX_READING_CHAPTER_INDEX, "$label 章节")
        val offset = requireInt(value, "offset", 0, Limits.MAX_READING_CHAPTER_OFFSET, "$label 偏移")
        val percent = requireInt(value, "percent", 0, 100, "$label 百分比")
        val title = optionalString(value, "chapterTitle", "$label 章节标题", Limits.MAX_READING_CHAPTER_TITLE).orEmpty()
        val lastReadAt = optionalLong(value, "lastReadAt", 0L, nowMs + CLOCK_SKEW_MS, "$label 最后阅读时间") ?: 0L
        if (lastReadAt in 1 until 946684800000L) throw BackupFormatException("$label 最后阅读时间无效")
        return ReadingBackupProgress(chapter, offset, percent, title, lastReadAt)
    }

    private fun encodePendingProgress(pending: ReadingBackupPending): JSONObject = JSONObject().apply {
        put("identity", encodeIdentity(
            BackupBookIdentity(
                pending.name,
                pending.format ?: bookFormatOf(pending.name),
                pending.sizeBytes ?: 0L,
                pending.contentFingerprint ?: "",
                pending.contentFingerprint,
            ),
        ))
        put("progress", encodeReadingProgress(pending.progress))
        put("reason", pending.reason.wireName())
        pending.backupId?.let { put("backupId", it) }
        put("importedAt", pending.importedAt)
    }

    private fun parsePendingProgress(item: JSONObject, nowMs: Long): ReadingBackupPending {
        val identity = parseIdentity(item.optJSONObject("identity") ?: item, "待匹配进度", allowEmptySha = true)
        val progress = parseReadingProgress(item.optJSONObject("progress"), nowMs, "待匹配进度“${identity.name}”")
            ?: throw BackupFormatException("待匹配进度“${identity.name}”缺少位置")
        val reason = when (requireString(item, "reason", "待匹配原因", 32)) {
            "missing" -> PendingReason.MISSING
            "mismatch" -> PendingReason.MISMATCH
            else -> PendingReason.INVALID
        }
        val backupId = optionalString(item, "backupId", "备份 ID", 64)
        if (backupId != null && !BACKUP_ID.matches(backupId)) throw BackupFormatException("待匹配进度备份 ID 无效")
        val importedAt = optionalLong(item, "importedAt", 0L, Long.MAX_VALUE, "恢复时间") ?: 0L
        return ReadingBackupPending(
            name = identity.name,
            format = identity.format,
            sizeBytes = identity.sizeBytes,
            contentFingerprint = identity.contentFingerprint,
            progress = progress,
            reason = reason,
            backupId = backupId,
            importedAt = importedAt,
        )
    }

    // ---------------------------------------------------------------- settings

    fun encodeSettings(settings: SettingsBackup): String = JSONObject().apply {
        put("entries", JSONArray().apply {
            for (entry in settings.entries) {
                put(JSONObject().put("key", entry.key).put("type", entry.type).put("value", entry.value))
            }
        })
    }.toString(2)

    fun parseSettings(text: String): SettingsBackup {
        val root = parseObject(text)
        val array = requireArray(root, "entries", Limits.MAX_FULL_BACKUP_SETTINGS, "设置项")
        val result = ArrayList<SettingBackupEntry>(array.length())
        val seen = HashSet<String>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
                ?: throw BackupFormatException("设置项第 ${index + 1} 项不是对象")
            val key = requireString(item, "key", "设置键", 64)
            if (!Regex("[A-Za-z][A-Za-z0-9_]{0,63}").matches(key)) {
                throw BackupFormatException("设置键无效：$key")
            }
            if (!seen.add(key)) throw BackupFormatException("设置项重复：$key")
            val type = requireString(item, "type", "设置类型", 16)
            val raw = item.opt("value")
            val value: Any = when (type) {
                "int" -> {
                    val number = integral(raw) ?: throw BackupFormatException("设置 $key 不是整数")
                    if (number < Int.MIN_VALUE || number > Int.MAX_VALUE) {
                        throw BackupFormatException("设置 $key 超出整数范围")
                    }
                    number.toInt()
                }
                "long" -> integral(raw) ?: throw BackupFormatException("设置 $key 不是整数")
                "bool" -> raw as? Boolean ?: throw BackupFormatException("设置 $key 不是布尔值")
                "string" -> raw as? String ?: throw BackupFormatException("设置 $key 不是文本")
                // 未来版本可能新增类型；保留原值文本，让当前 DataStore 选择忽略，
                // 而不是因为一个不认识的字段拒绝整份恢复。
                else -> raw?.toString() ?: ""
            }
            result.add(SettingBackupEntry(key, type, value))
        }
        return SettingsBackup(result)
    }

    // ------------------------------------------------------------------ common

    fun encodeIdentity(identity: BackupBookIdentity): JSONObject = JSONObject().apply {
        put("name", identity.name)
        put("format", identity.format)
        put("sizeBytes", identity.sizeBytes)
        put("sha256", identity.sha256)
        identity.contentFingerprint?.let { put("contentFingerprint", it) }
    }

    fun parseIdentity(
        item: JSONObject,
        label: String,
        allowEmptySha: Boolean = false,
    ): BackupBookIdentity {
        val name = requireString(item, "name", "$label 书名", Limits.MAX_READING_BOOK_NAME)
        validateBookName(name, label)
        val format = requireString(item, "format", "$label 格式", 16)
        validateFormat(format)
        val size = requireLong(item, "sizeBytes", 0L, Limits.MAX_FULL_BACKUP_ENTRY_BYTES, "$label 大小")
        val rawSha = requireString(item, "sha256", "$label SHA-256", 64).lowercase(Locale.ROOT)
        if (rawSha.isEmpty() && !allowEmptySha) throw BackupFormatException("$label SHA-256 无效")
        if (rawSha.isNotEmpty() && !SHA.matches(rawSha)) throw BackupFormatException("$label SHA-256 无效")
        val sha = rawSha
        val fingerprint = optionalString(item, "contentFingerprint", "$label 内容指纹", Limits.MAX_READING_FINGERPRINT)
        if (fingerprint != null && !Regex("[0-9a-fA-F]{64}").matches(fingerprint)) {
            throw BackupFormatException("$label 内容指纹无效")
        }
        return BackupBookIdentity(name, format, size, sha, fingerprint?.lowercase(Locale.ROOT))
    }

    fun validateBookName(raw: String, label: String) {
        if (raw.isBlank()) throw BackupFormatException("$label 文件名为空")
        if (raw.length > Limits.MAX_READING_BOOK_NAME) throw BackupFormatException("$label 文件名过长")
        if (raw.any { it < ' ' || it == '/' || it == '\\' }) {
            throw BackupFormatException("$label 文件名包含非法字符")
        }
        if (raw == "." || raw == "..") throw BackupFormatException("$label 文件名无效")
        val lower = raw.lowercase(Locale.ROOT)
        if (!lower.endsWith(".txt") && !lower.endsWith(".epub")) {
            throw BackupFormatException("$label 不是 TXT / EPUB 文件")
        }
    }

    fun negotiateFormat(raw: String): String = when (raw.uppercase(Locale.ROOT)) {
        "TXT" -> "TXT"
        "EPUB" -> "EPUB"
        else -> throw BackupFormatException("书籍格式无效：$raw")
    }

    fun safePath(path: String): Boolean {
        if (path.isEmpty() || path.length > 1024) return false
        if (path.startsWith("/") || path.contains('\\') || path.contains('\u0000')) return false
        if (path.endsWith("/") || path != path.trim()) return false
        if (path.any { it.isISOControl() }) return false
        // ZIP 名称必须已经是 NFC，避免同一视觉路径在校验/落盘时被不同规范化形式绕过。
        if (path != Normalizer.normalize(path, Normalizer.Form.NFC)) return false
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
        return true
    }

    private fun validateFormat(raw: String) {
        negotiateFormat(raw)
    }

    private fun parseDate(raw: String, today: LocalDate, label: String): String {
        if (!DATE.matches(raw)) throw BackupFormatException("$label 日期格式无效：$raw")
        val parsed = try {
            LocalDate.parse(raw, ISO_DATE)
        } catch (_: DateTimeParseException) {
            throw BackupFormatException("$label 日期无效：$raw")
        }
        if (parsed.isBefore(MIN_DATE) || parsed.isAfter(today)) {
            throw BackupFormatException("$label 日期超出范围：$raw")
        }
        return raw
    }

    private fun parseObject(text: String): JSONObject = try {
        val tokenizer = JSONTokener(text)
        val value = tokenizer.nextValue()
        if (value !is JSONObject) throw BackupFormatException("JSON 格式损坏")
        if (tokenizer.nextClean() != 0.toChar()) throw BackupFormatException("JSON 末尾有多余内容")
        value
    } catch (error: BackupFormatException) {
        throw error
    } catch (_: JSONException) {
        throw BackupFormatException("JSON 格式损坏")
    }

    private fun requireArray(root: JSONObject, key: String, max: Int, label: String): JSONArray {
        val value = root.opt(key)
        if (value !is JSONArray) throw BackupFormatException("$label 字段缺失或不是数组")
        if (value.length() > max) throw BackupFormatException("$label 数据过多")
        return value
    }

    private fun optionalArray(root: JSONObject, key: String, max: Int, label: String): JSONArray? {
        if (!root.has(key) || root.isNull(key)) return null
        val value = root.opt(key)
        if (value !is JSONArray) throw BackupFormatException("$label 字段不是数组")
        if (value.length() > max) throw BackupFormatException("$label 数据过多")
        return value
    }

    private fun requireString(item: JSONObject, key: String, label: String, max: Int): String {
        val value = item.opt(key)
        if (value !is String) throw BackupFormatException("$label 字段缺失或不是文本")
        if (value.length > max) throw BackupFormatException("$label 过长")
        return value
    }

    private fun optionalString(item: JSONObject, key: String, label: String, max: Int): String? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = item.opt(key)
        if (value !is String) throw BackupFormatException("$label 字段不是文本")
        if (value.length > max) throw BackupFormatException("$label 过长")
        return value
    }

    private fun requireInt(item: JSONObject, key: String, min: Int, max: Int, label: String): Int {
        val value = integral(item.opt(key)) ?: throw BackupFormatException("$label 必须是整数")
        if (value < min || value > max) throw BackupFormatException("$label 超出范围")
        return value.toInt()
    }

    private fun requireLong(item: JSONObject, key: String, min: Long, max: Long, label: String): Long {
        val value = integral(item.opt(key)) ?: throw BackupFormatException("$label 必须是整数")
        if (value < min || value > max) throw BackupFormatException("$label 超出范围")
        return value
    }

    private fun optionalLong(item: JSONObject, key: String, min: Long, max: Long, label: String): Long? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = integral(item.opt(key)) ?: throw BackupFormatException("$label 必须是整数")
        if (value < min || value > max) throw BackupFormatException("$label 超出范围")
        return value
    }

    private fun optionalBool(item: JSONObject, key: String, label: String): Boolean? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = item.opt(key)
        if (value !is Boolean) throw BackupFormatException("$label 字段不是布尔值")
        return value
    }

    private fun integral(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }
}

internal class BackupFormatException(message: String) : Exception(message)
