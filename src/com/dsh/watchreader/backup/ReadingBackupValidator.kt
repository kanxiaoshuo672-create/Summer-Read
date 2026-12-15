package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingCollectionsCodec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * 统一阅读数据备份的严格解析与校验。
 *
 * 这里只做纯 JVM 校验，不读 SharedPreferences、不打开书籍文件。恢复阶段的
 * “书籍是否存在/文件是否被替换/章节是否越界”由 Importer 和 Manager 完成。
 */
internal object ReadingBackupValidator {
    private val DATE_PATTERN = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val FINGERPRINT_PATTERN = Regex("[0-9a-fA-F]{${Limits.MAX_READING_FINGERPRINT}}")
    private val BACKUP_ID_PATTERN = Regex("[A-Za-z0-9._-]{1,64}")
    private val ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE
    private val MIN_EPOCH_MS = 946684800000L // 2000-01-01T00:00:00Z
    private val MIN_DATE: LocalDate = LocalDate.of(2000, 1, 1)
    private const val CLOCK_SKEW_MS = 5 * 60 * 1000L
    private const val CLOCK_SKEW_DAYS = 1L

    sealed interface ParseResult {
        data class Success(val backup: ReadingBackup) : ParseResult
        data class Failure(val message: String) : ParseResult
    }

    fun parse(
        text: String?,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ParseResult {
        if (text.isNullOrBlank()) return ParseResult.Failure("备份文件为空")
        if (text.toByteArray(Charsets.UTF_8).size > Limits.MAX_READING_BACKUP_BYTES) {
            return ParseResult.Failure("备份文件过大")
        }
        return try {
            val tokenizer = JSONTokener(text)
            val value = tokenizer.nextValue()
            if (value !is JSONObject) return ParseResult.Failure("备份文件不是 JSON 对象")
            if (tokenizer.nextClean() != 0.toChar()) {
                return ParseResult.Failure("备份文件末尾有多余内容")
            }
            ParseResult.Success(parseRoot(value, nowMs, zone))
        } catch (invalid: InvalidBackup) {
            ParseResult.Failure(invalid.message ?: "备份文件格式不正确")
        } catch (_: JSONException) {
            ParseResult.Failure("备份文件格式不正确")
        } catch (_: Exception) {
            ParseResult.Failure("备份文件格式不正确")
        }
    }

    /** 读取本地 pending 列表；损坏时返回空列表，不能因此阻断正常的备份/恢复流程。 */
    fun parsePendingList(text: String?, nowMs: Long = System.currentTimeMillis()): List<ReadingBackupPending> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(text)
            if (array.length() > Limits.MAX_READING_PENDING) return emptyList()
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                runCatching { parsePending(item, nowMs) }.getOrNull()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseRoot(root: JSONObject, nowMs: Long, zone: ZoneId): ReadingBackup {
        val app = optionalString(root, "app", "app 字段", 64)
        if (app != null && app != ReadingBackupFormat.APP_NAME) {
            throw InvalidBackup("不是 Summer Read 的阅读数据备份")
        }
        val formatValue = integral(root.opt("format")) ?: throw InvalidBackup("备份缺少版本号")
        if (formatValue != ReadingBackupFormat.LEGACY.toLong() &&
            formatValue != ReadingBackupFormat.CURRENT.toLong()
        ) {
            throw InvalidBackup("备份版本 $formatValue 不受支持，请升级 Summer Read")
        }
        val format = formatValue.toInt()
        val nowLimit = nowMs + CLOCK_SKEW_MS
        val backupId = if (format == ReadingBackupFormat.CURRENT) {
            requiredBackupId(root)
        } else {
            null
        }
        val exportedAt = if (format == ReadingBackupFormat.CURRENT) {
            requiredLong(root, "exportedAt", MIN_EPOCH_MS, nowLimit, "导出时间")
        } else {
            optionalLong(root, "exportedAt", 0L, nowLimit, "导出时间") ?: 0L
        }
        val exportedAtText = optionalString(root, "exportedAtText", "导出时间文本", 64)
        val timeZone = optionalString(root, "timeZone", "时区", 64)?.also {
            try {
                ZoneId.of(it)
            } catch (_: Exception) {
                throw InvalidBackup("备份时区无效")
            }
        }

        val daysArray = requiredArray(root, "days", Limits.MAX_READING_BACKUP_DAYS, "每日统计")
        val days = parseDays(daysArray, nowMs, zone)
        val booksArray = requiredArray(root, "books", Limits.MAX_READING_BACKUP_BOOKS, "书籍列表")
        val books = parseBooks(booksArray, format, nowMs)
        if (days.isEmpty() && books.isEmpty() && root.opt("lastBook") == null) {
            throw InvalidBackup("备份里没有阅读数据")
        }

        val total = requiredInt(root, "totalSeconds", 0, Int.MAX_VALUE, "累计阅读时长")
        if (format == ReadingBackupFormat.CURRENT) {
            val bookSum = books.sumOf { it.seconds.toLong() }
            if (bookSum > Int.MAX_VALUE) throw InvalidBackup("书籍累计时长超出范围")
            // 旧版本可能只记录了总时长（或只记录了分书时长），恢复时保留较大的
            // 累计值，不再因为历史数据不一致而拒绝整份备份。
            if (total.toLong() < bookSum) {
                throw InvalidBackup("总阅读时长小于书籍时长之和")
            }
            val daySum = days.sumOf { it.seconds.toLong() }
            if (daySum > total.toLong()) throw InvalidBackup("每日阅读时长之和超过累计时长")
        }

        val lastBook = if (format == ReadingBackupFormat.CURRENT) parseLastBook(root, nowMs) else null
        if (lastBook != null && books.none { it.name == lastBook.name }) {
            throw InvalidBackup("最近阅读书籍不在书籍列表中")
        }
        val pending = if (format == ReadingBackupFormat.CURRENT) {
            val pendingArray = optionalArray(root, "pending", Limits.MAX_READING_PENDING, "待恢复进度")
            pendingArray?.let { parsePendingArray(it, nowMs) } ?: emptyList()
        } else {
            emptyList()
        }

        val collections = if (format == ReadingBackupFormat.CURRENT) parseCollections(root) else null
        val dayBooks = if (format == ReadingBackupFormat.CURRENT) {
            parseDayBooks(root, books, zone)
        } else {
            emptyList()
        }

        return ReadingBackup(
            format = format,
            backupId = backupId,
            exportedAt = exportedAt,
            exportedAtText = exportedAtText,
            timeZone = timeZone,
            totalSeconds = total,
            days = days,
            books = books,
            lastBook = lastBook,
            pending = pending,
            collections = collections,
            dayBooks = dayBooks,
        )
    }

    /**
     * 可选的每日 × 单书明细。字段缺失时返回空列表，旧备份仍按原来的聚合数据恢复；
     * 一旦出现，就必须引用 books 中存在的书籍，日期/秒数/百分点都要在范围内。
     */
    private fun parseDayBooks(
        root: JSONObject,
        books: List<ReadingBackupBook>,
        zone: ZoneId,
    ): List<ReadingBackupDayBook> {
        val array = optionalArray(
            root, "dayBooks", Limits.MAX_READING_BACKUP_DAY_BOOKS, "每日明细",
        ) ?: return emptyList()
        val known = books.mapTo(HashSet()) { it.name }
        val today = LocalDate.now(zone).plusDays(CLOCK_SKEW_DAYS)
        val seen = HashSet<String>()
        val knownIds = books.mapNotNullTo(HashSet()) { it.bookId }
        val result = ArrayList<ReadingBackupDayBook>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: throw InvalidBackup("每日明细第 ${index + 1} 项不是对象")
            val date = requiredString(item, "date", "每日明细日期", 10)
            if (!DATE_PATTERN.matches(date)) throw InvalidBackup("每日明细日期格式无效：$date")
            val parsedDate = try {
                LocalDate.parse(date, ISO_DATE)
            } catch (_: DateTimeParseException) {
                throw InvalidBackup("每日明细日期无效：$date")
            }
            if (parsedDate.isBefore(MIN_DATE) || parsedDate.isAfter(today)) {
                throw InvalidBackup("每日明细日期超出范围：$date")
            }
            val name = validateBookName(
                requiredString(item, "name", "每日明细文件名", Limits.MAX_READING_BOOK_NAME),
                "每日明细",
            )
            val bookId = optionalBookId(item, "每日明细")
            if (bookId != null) {
                if (bookId !in knownIds) throw InvalidBackup("每日明细引用了不存在的书籍身份：$bookId")
                if (!seen.add("$date|$bookId")) throw InvalidBackup("每日明细重复：$date / $bookId")
            } else {
                if (name !in known) throw InvalidBackup("每日明细引用了不存在的书籍：$name")
                if (!seen.add("$date|$name")) throw InvalidBackup("每日明细重复：$date / $name")
            }
            val seconds = requiredInt(
                item, "seconds", 0, Limits.MAX_READING_BACKUP_DAY_SECONDS, "每日明细时长",
            )
            val progress = requiredInt(
                item, "progress", 0, Limits.MAX_READING_BACKUP_DAY_PROGRESS, "每日明细进度",
            )
            result.add(ReadingBackupDayBook(date, name, seconds, progress, bookId))
        }
        return result.sortedWith(compareBy({ it.date }, { it.name }))
    }

    /** 可选的手动合集；字段缺失返回 null（恢复时保留本机合集）。 */
    private fun parseCollections(root: JSONObject): List<ReadingCollection>? {
        val array = optionalArray(root, "collections", Limits.MAX_COLLECTIONS, "合集") ?: return null
        val result = ArrayList<ReadingCollection>(array.length())
        val seen = HashSet<String>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: throw InvalidBackup("合集第 ${index + 1} 项不是对象")
            val name = ReadingCollectionsCodec.normalizeName(
                requiredString(item, "name", "合集名", Limits.MAX_COLLECTION_NAME * 2),
            ) ?: throw InvalidBackup("合集名无效")
            val booksArray = requiredArray(item, "books", Limits.MAX_COLLECTION_BOOKS, "合集书籍")
            val books = ArrayList<String>()
            for (bookIndex in 0 until booksArray.length()) {
                val raw = booksArray.opt(bookIndex)
                if (raw !is String) throw InvalidBackup("合集“$name”的书籍项不是文本")
                val book = validateBookName(raw, "合集“$name”的书籍")
                if (book in books) continue
                books.add(book)
            }
            if (books.isEmpty()) continue
            if (!seen.add(name.lowercase(Locale.ROOT))) throw InvalidBackup("合集重复：$name")
            result.add(ReadingCollection(name, books))
        }
        return result
    }

    private fun parseDays(array: JSONArray, nowMs: Long, zone: ZoneId): List<ReadingBackupDay> {
        val today = LocalDate.now(zone).plusDays(CLOCK_SKEW_DAYS)
        val seen = HashSet<String>()
        val result = ArrayList<ReadingBackupDay>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: throw InvalidBackup("每日统计第 ${index + 1} 项不是对象")
            val date = requiredString(item, "date", "日期", 10)
            if (!DATE_PATTERN.matches(date)) throw InvalidBackup("每日统计日期格式无效：$date")
            val parsed = try {
                LocalDate.parse(date, ISO_DATE)
            } catch (_: DateTimeParseException) {
                throw InvalidBackup("每日统计日期无效：$date")
            }
            if (parsed.isBefore(MIN_DATE) || parsed.isAfter(today)) {
                throw InvalidBackup("每日统计日期超出范围：$date")
            }
            if (!seen.add(date)) throw InvalidBackup("每日统计日期重复：$date")
            val seconds = requiredInt(item, "seconds", 0, Limits.MAX_READING_BACKUP_DAY_SECONDS, "每日时长")
            result.add(ReadingBackupDay(date, seconds))
        }
        return result.sortedBy { it.date }
    }

    private fun parseBooks(array: JSONArray, format: Int, nowMs: Long): List<ReadingBackupBook> {
        val seen = HashSet<String>()
        val result = ArrayList<ReadingBackupBook>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: throw InvalidBackup("书籍第 ${index + 1} 项不是对象")
            val name = parseBookName(item, "书籍第 ${index + 1} 项")
            val bookId = if (format == ReadingBackupFormat.LEGACY) null else optionalBookId(item, "书籍")
            if (!seen.add(bookId ?: name)) throw InvalidBackup("备份中的书籍重复：$name")
            val seconds = requiredInt(item, "seconds", 0, Int.MAX_VALUE, "书籍阅读时长")
            if (format == ReadingBackupFormat.LEGACY) {
                result.add(ReadingBackupBook(name, null, null, null, seconds, null))
                continue
            }
            val bookFormat = optionalBookFormat(item)
            val size = optionalLong(item, "sizeBytes", 1L, Limits.SAF_BYTES, "书籍文件大小")
            val fingerprint = optionalFingerprint(item)
            val progress = parseProgress(item, nowMs, "书籍“$name”")
            result.add(ReadingBackupBook(name, bookFormat, size, fingerprint, seconds, progress, bookId))
        }
        return result.sortedBy { it.name }
    }

    private fun parseLastBook(root: JSONObject, nowMs: Long): ReadingBackupLastBook? {
        if (!root.has("lastBook") || root.isNull("lastBook")) return null
        val item = root.opt("lastBook")
        if (item !is JSONObject) throw InvalidBackup("最近阅读书籍字段不是对象")
        val name = parseBookName(item, "最近阅读书籍")
        val progress = parseProgress(item, nowMs, "最近阅读书籍")
        return ReadingBackupLastBook(name, progress)
    }

    private fun parsePendingArray(array: JSONArray, nowMs: Long): List<ReadingBackupPending> {
        val seen = HashSet<String>()
        val result = ArrayList<ReadingBackupPending>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: throw InvalidBackup("待恢复进度第 ${index + 1} 项不是对象")
            val pending = parsePending(item, nowMs)
            val key = pendingKey(pending.name, pending.sizeBytes, pending.contentFingerprint)
            if (!seen.add(key)) continue
            result.add(pending)
        }
        return result
    }

    private fun parsePending(item: JSONObject, nowMs: Long): ReadingBackupPending {
        val name = parseBookName(item, "待恢复进度")
        val progress = parseProgress(item, nowMs, "待恢复进度“$name”")
            ?: throw InvalidBackup("待恢复进度缺少阅读位置")
        val reason = when (requiredString(item, "reason", "待恢复原因", 32)) {
            "missing" -> PendingReason.MISSING
            "mismatch" -> PendingReason.MISMATCH
            else -> PendingReason.INVALID
        }
        val backupId = optionalString(item, "backupId", "备份 ID", 64)
        if (backupId != null && !BACKUP_ID_PATTERN.matches(backupId)) {
            throw InvalidBackup("待恢复进度中的备份 ID 无效")
        }
        val importedAt = optionalLong(item, "importedAt", MIN_EPOCH_MS, nowMs + CLOCK_SKEW_MS, "恢复时间") ?: 0L
        return ReadingBackupPending(
            name = name,
            format = optionalBookFormat(item),
            sizeBytes = optionalLong(item, "sizeBytes", 1L, Limits.SAF_BYTES, "书籍文件大小"),
            contentFingerprint = optionalFingerprint(item),
            progress = progress,
            reason = reason,
            backupId = backupId,
            importedAt = importedAt,
        )
    }

    private fun parseProgress(item: JSONObject, nowMs: Long, label: String): ReadingBackupProgress? {
        if (!item.has("progress") || item.isNull("progress")) return null
        val value = item.opt("progress")
        if (value !is JSONObject) throw InvalidBackup("$label 阅读位置不是对象")
        val chapter = requiredInt(value, "chapter", 0, Limits.MAX_READING_CHAPTER_INDEX, "$label 章节")
        val offset = requiredInt(value, "offset", 0, Limits.MAX_READING_CHAPTER_OFFSET, "$label 偏移")
        val percent = requiredInt(value, "percent", 0, 100, "$label 百分比")
        val title = optionalString(value, "chapterTitle", "$label 章节标题", Limits.MAX_READING_CHAPTER_TITLE) ?: ""
        val lastReadAt = optionalLong(
            value, "lastReadAt", 0L, nowMs + CLOCK_SKEW_MS, "$label 最后阅读时间",
        ) ?: 0L
        if (lastReadAt in 1 until MIN_EPOCH_MS) throw InvalidBackup("$label 最后阅读时间无效")
        return ReadingBackupProgress(chapter, offset, percent, title, lastReadAt)
    }

    private fun parseBookName(item: JSONObject, label: String): String =
        validateBookName(requiredString(item, "name", "$label 文件名", Limits.MAX_READING_BOOK_NAME), label)

    private fun validateBookName(raw: String, label: String): String {
        if (raw.isBlank()) throw InvalidBackup("$label 文件名为空")
        if (raw.length > Limits.MAX_READING_BOOK_NAME) throw InvalidBackup("$label 文件名过长")
        if (raw.any { it < ' ' || it == '/' || it == '\\' }) {
            throw InvalidBackup("$label 文件名包含非法字符")
        }
        if (raw == "." || raw == "..") throw InvalidBackup("$label 文件名无效")
        val lower = raw.lowercase(Locale.ROOT)
        if (!lower.endsWith(".txt") && !lower.endsWith(".epub")) {
            throw InvalidBackup("$label 不是 TXT / EPUB 文件")
        }
        return raw
    }

    private fun optionalBookFormat(item: JSONObject): String? {
        val raw = optionalString(item, "format", "书籍格式", 16) ?: return null
        return when (raw.uppercase(Locale.ROOT)) {
            "TXT" -> "TXT"
            "EPUB" -> "EPUB"
            else -> throw InvalidBackup("备份中的书籍格式无效：$raw")
        }
    }

    private fun optionalFingerprint(item: JSONObject): String? {
        val raw = optionalString(item, "contentFingerprint", "内容指纹", Limits.MAX_READING_FINGERPRINT) ?: return null
        if (!FINGERPRINT_PATTERN.matches(raw)) throw InvalidBackup("备份中的内容指纹无效")
        return raw.lowercase(Locale.ROOT)
    }

    private fun requiredBackupId(root: JSONObject): String {
        val id = requiredString(root, "backupId", "备份 ID", 64)
        if (!BACKUP_ID_PATTERN.matches(id)) throw InvalidBackup("备份 ID 无效")
        return id
    }

    private fun requiredArray(root: JSONObject, key: String, max: Int, label: String): JSONArray {
        val value = root.opt(key)
        if (value !is JSONArray) throw InvalidBackup("$label 字段缺失或不是数组")
        if (value.length() > max) throw InvalidBackup("$label 数据过多")
        return value
    }

    private fun optionalArray(root: JSONObject, key: String, max: Int, label: String): JSONArray? {
        if (!root.has(key) || root.isNull(key)) return null
        val value = root.opt(key)
        if (value !is JSONArray) throw InvalidBackup("$label 字段不是数组")
        if (value.length() > max) throw InvalidBackup("$label 数据过多")
        return value
    }

    private fun requiredString(item: JSONObject, key: String, label: String, max: Int): String {
        val value = item.opt(key)
        if (value !is String) throw InvalidBackup("$label 字段缺失或不是文本")
        if (value.length > max) throw InvalidBackup("$label 过长")
        return value
    }

    private fun optionalBookId(item: JSONObject, label: String): String? {
        val value = optionalString(item, "bookId", "$label 书籍身份", 128)?.trim()
        if (value != null && value.isEmpty()) throw InvalidBackup("$label 书籍身份为空")
        return value?.takeIf { it.isNotEmpty() }
    }

    private fun optionalString(item: JSONObject, key: String, label: String, max: Int): String? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = item.opt(key)
        if (value !is String) throw InvalidBackup("$label 字段不是文本")
        if (value.length > max) throw InvalidBackup("$label 过长")
        return value
    }

    private fun requiredInt(item: JSONObject, key: String, min: Int, max: Int, label: String): Int {
        val value = integral(item.opt(key)) ?: throw InvalidBackup("$label 必须是整数")
        if (value < min || value > max) throw InvalidBackup("$label 超出范围")
        return value.toInt()
    }

    private fun requiredLong(item: JSONObject, key: String, min: Long, max: Long, label: String): Long {
        val value = integral(item.opt(key)) ?: throw InvalidBackup("$label 必须是整数")
        if (value < min || value > max) throw InvalidBackup("$label 超出范围")
        return value
    }

    private fun optionalLong(item: JSONObject, key: String, min: Long, max: Long, label: String): Long? {
        if (!item.has(key) || item.isNull(key)) return null
        val value = integral(item.opt(key)) ?: throw InvalidBackup("$label 必须是整数")
        if (value < min || value > max) throw InvalidBackup("$label 超出范围")
        return value
    }

    private fun integral(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    fun pendingKey(name: String, size: Long?, fingerprint: String?): String =
        "$name|${size ?: -1}|${fingerprint.orEmpty()}"

    private class InvalidBackup(message: String) : Exception(message)
}
