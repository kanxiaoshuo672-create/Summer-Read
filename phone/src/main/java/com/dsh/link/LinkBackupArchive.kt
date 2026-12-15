package com.dsh.link

import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

internal class BackupArchiveException(message: String) : Exception(message)

/**
 * 只读取 Summer Read 完整备份中的 manifest 与阅读时长，不把书籍解压到手机。
 * 文件已经由蓝牙传输做过整包 SHA-256，这里再做格式和大小边界校验。
 */
internal object LinkBackupArchive {
    private const val MAX_MANIFEST_BYTES = 1024L * 1024L
    private const val MAX_STATS_BYTES = 16L * 1024L * 1024L
    private const val MAX_DAYS = 10000
    private const val MAX_BOOKS = 10000
    private const val MAX_DAY_BOOKS = 20000
    private const val MAX_BOOK_NAME = 512
    private const val MAX_TIME_ZONE = 64

    fun parse(archive: File): LinkReadingSnapshot {
        ZipFile(archive).use { zip ->
            val manifestText = readEntry(zip, "manifest.json", MAX_MANIFEST_BYTES)
                ?.toString(Charsets.UTF_8)
                ?: throw BackupArchiveException("缺少备份清单")
            val manifest = objectOf(manifestText, "备份清单")
            if (manifest.optString("app") != "Summer Read" ||
                manifest.optString("format") != "summer-read-full"
            ) {
                throw BackupArchiveException("不是 Summer Read 完整备份")
            }
            requireInt(manifest, "formatVersion", 1, 1, "备份版本")
            val categories = categories(manifest)
            val hasStats = "READING_STATS" in categories
            val timeZone = manifest.optString("timeZone").trim()
            if (timeZone.length > MAX_TIME_ZONE) throw BackupArchiveException("备份时区无效")
            runCatching { java.time.ZoneId.of(timeZone) }
                .getOrElse { throw BackupArchiveException("备份时区无效") }
            val createdAt = manifest.optLong("createdAt").takeIf { it > 0L }
                ?: throw BackupArchiveException("备份时间无效")
            val stats = if (hasStats) {
                val statsText = readEntry(zip, "data/reading_stats.json", MAX_STATS_BYTES)
                    ?.toString(Charsets.UTF_8)
                    ?: throw BackupArchiveException("缺少阅读时长数据")
                parseStats(objectOf(statsText, "阅读时长"))
            } else {
                null
            }
            return LinkReadingSnapshot(
                backupName = archive.name,
                backupCreatedAt = createdAt,
                backupCreatedAtText = manifest.optString("createdAtText"),
                appVersion = manifest.optString("appVersion").take(64),
                timeZone = timeZone,
                categories = categories,
                archiveSize = archive.length(),
                receivedAt = 0L,
                totalSeconds = stats?.totalSeconds ?: 0,
                days = stats?.days.orEmpty(),
                books = stats?.books.orEmpty(),
                dayBooks = stats?.dayBooks.orEmpty(),
                hasStats = hasStats,
            )
        }
    }

    private data class ParsedStats(
        val totalSeconds: Int,
        val days: List<LinkDayReading>,
        val books: List<LinkBookReading>,
        val dayBooks: List<LinkDayBookReading>,
    )

    private fun parseStats(root: JSONObject): ParsedStats {
        val total = requireInt(root, "totalSeconds", 0, Int.MAX_VALUE, "累计阅读时长")
        val daysArray = requireArray(root, "days", MAX_DAYS, "每日统计")
        val days = (0 until daysArray.length()).map { index ->
            val item = objectAt(daysArray, index, "每日统计")
            LinkDayReading(
                date = dateField(item, "每日统计"),
                seconds = requireInt(item, "seconds", 0, Int.MAX_VALUE, "每日时长"),
            )
        }
        val booksArray = requireArray(root, "books", MAX_BOOKS, "书籍时长")
        val books = (0 until booksArray.length()).map { index ->
            val item = objectAt(booksArray, index, "书籍时长")
            LinkBookReading(
                name = nameField(item, "书籍时长"),
                bookId = optionalId(item, "书籍时长"),
                seconds = requireInt(item, "seconds", 0, Int.MAX_VALUE, "书籍时长"),
            )
        }
        val dayBooksArray = root.optJSONArray("dayBooks")
        if (dayBooksArray != null && dayBooksArray.length() > MAX_DAY_BOOKS) {
            throw BackupArchiveException("每日明细过多")
        }
        val dayBooks = if (dayBooksArray == null) {
            emptyList()
        } else {
            (0 until dayBooksArray.length()).map { index ->
                val item = objectAt(dayBooksArray, index, "每日明细")
                LinkDayBookReading(
                    date = dateField(item, "每日明细"),
                    name = nameField(item, "每日明细"),
                    bookId = optionalId(item, "每日明细"),
                    seconds = requireInt(item, "seconds", 0, Int.MAX_VALUE, "每日明细时长"),
                    progress = requireInt(item, "progress", 0, 10000, "每日明细进度"),
                )
            }
        }
        return ParsedStats(
            totalSeconds = total,
            days = days.sortedBy { it.date },
            books = books.sortedWith(compareBy({ it.name }, { it.bookId })),
            dayBooks = dayBooks.sortedWith(compareBy({ it.date }, { it.name }, { it.bookId })),
        )
    }

    private fun categories(manifest: JSONObject): List<String> {
        val array = requireArray(manifest, "categories", 5, "备份类别")
        val result = ArrayList<String>(array.length())
        for (index in 0 until array.length()) {
            val raw = array.opt(index)
            if (raw !is String || raw.isBlank()) {
                throw BackupArchiveException("备份类别无效")
            }
            if (raw !in result) result += raw
        }
        if (result.isEmpty()) throw BackupArchiveException("备份没有数据类别")
        return result
    }

    private fun objectOf(text: String, label: String): JSONObject = try {
        JSONObject(text)
    } catch (_: Exception) {
        throw BackupArchiveException("${label}格式错误")
    }

    private fun objectAt(array: JSONArray, index: Int, label: String): JSONObject =
        array.optJSONObject(index) ?: throw BackupArchiveException("${label}第 ${index + 1} 项格式错误")

    private fun requireArray(root: JSONObject, key: String, max: Int, label: String): JSONArray {
        val array = root.optJSONArray(key) ?: throw BackupArchiveException("${label}缺失")
        if (array.length() > max) throw BackupArchiveException("${label}过多")
        return array
    }

    private fun requireInt(
        root: JSONObject,
        key: String,
        min: Int,
        max: Int,
        label: String,
    ): Int {
        val value = root.opt(key)
        val number = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw BackupArchiveException("${label}格式错误")
        }
        if (number < min || number > max) throw BackupArchiveException("${label}超出范围")
        return number.toInt()
    }

    private fun dateField(item: JSONObject, label: String): String {
        val raw = item.optString("date", "").trim()
        val parsed = runCatching { LocalDate.parse(raw) }.getOrNull()
            ?: throw BackupArchiveException("${label}日期无效")
        return parsed.toString()
    }

    private fun nameField(item: JSONObject, label: String): String {
        val name = item.optString("name", "").trim()
        if (name.isEmpty() || name.length > MAX_BOOK_NAME) {
            throw BackupArchiveException("${label}书名无效")
        }
        return name
    }

    private fun optionalId(item: JSONObject, label: String): String {
        val id = item.optString("bookId", "").trim()
        if (id.length > 128) throw BackupArchiveException("${label}书籍身份无效")
        return id
    }

    private fun readEntry(zip: ZipFile, path: String, maxBytes: Long): ByteArray? {
        val entry = zip.getEntry(path) ?: return null
        if (entry.size > maxBytes) throw BackupArchiveException("$path 过大")
        val output = ByteArrayOutputStream()
        zip.getInputStream(entry).use { input ->
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                total += count
                if (total > maxBytes) throw BackupArchiveException("$path 过大")
                output.write(buffer, 0, count)
            }
        }
        if (entry.size >= 0 && output.size().toLong() != entry.size) {
            throw BackupArchiveException("$path 大小不一致")
        }
        return output.toByteArray()
    }
}
