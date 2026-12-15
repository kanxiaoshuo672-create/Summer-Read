package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.backup.BackupJson.parseObject
import com.dsh.watchreader.backup.BackupJson.requireString
import com.dsh.watchreader.backup.BackupJson.requireInt
import com.dsh.watchreader.backup.BackupJson.requireArray
import com.dsh.watchreader.backup.BackupJson.parseDate
import com.dsh.watchreader.backup.BackupJson.validateBookName
import com.dsh.watchreader.backup.BackupJson.optionalArray
import com.dsh.watchreader.backup.BackupJson.CLOCK_SKEW_DAYS
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** 阅读时长统计的编解码与内部一致性校验。 */
internal object FullBackupStatsCodec {
    // ------------------------------------------------------------------ stats

    fun encodeStats(stats: StatsBackup): String = JSONObject().apply {
        put("totalSeconds", stats.totalSeconds)
        put("days", JSONArray().apply {
            for (day in stats.days) put(JSONObject().put("date", day.date).put("seconds", day.seconds))
        })
        put("books", JSONArray().apply {
            for (book in stats.books) put(JSONObject().put("name", book.name).put("seconds", book.seconds)
                .also { if (!book.bookId.isNullOrBlank()) it.put("bookId", book.bookId) })
        })
        put("dayBooks", JSONArray().apply {
            for (detail in stats.dayBooks) {
                put(JSONObject().put("date", detail.date).put("name", detail.name)
                    .put("seconds", detail.seconds).put("progress", detail.progress)
                    .also { if (!detail.bookId.isNullOrBlank()) it.put("bookId", detail.bookId) })
            }
        })
        put("lastPercent", JSONArray().apply {
            for (item in stats.lastPercent) put(JSONObject().put("name", item.name).put("percent", item.percent)
                .also { if (!item.bookId.isNullOrBlank()) it.put("bookId", item.bookId) })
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
        val ids = HashSet<String>()
        for (index in 0 until booksArray.length()) {
            val item = booksArray.optJSONObject(index)
                ?: throw BackupFormatException("书籍时长第 ${index + 1} 项不是对象")
            val name = requireString(item, "name", "书名", Limits.MAX_READING_BOOK_NAME)
            validateBookName(name, "书籍时长")
            val bookId = optionalBookId(item, "书籍时长")
            if (bookId != null) {
                if (!ids.add(bookId)) throw BackupFormatException("书籍时长身份重复：$bookId")
                names.add(name)
            } else if (!names.add(name)) {
                throw BackupFormatException("书籍时长重复：$name")
            }
            val seconds = requireInt(item, "seconds", 0, Int.MAX_VALUE, "书籍时长")
            books.add(StatsBookSeconds(name, seconds, bookId))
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
                val bookId = optionalBookId(item, "每日明细")
                if (bookId != null) {
                    if (bookId !in ids) throw BackupFormatException("每日明细引用了不存在的书籍身份：$bookId")
                    if (!seen.add("$date|$bookId")) throw BackupFormatException("每日明细重复：$date / $bookId")
                } else {
                    if (name !in names) throw BackupFormatException("每日明细引用了不存在的书籍：$name")
                    if (!seen.add("$date|$name")) throw BackupFormatException("每日明细重复：$date / $name")
                }
                val seconds = requireInt(
                    item, "seconds", 0, Limits.MAX_READING_BACKUP_DAY_SECONDS, "每日明细时长",
                )
                val progress = requireInt(
                    item, "progress", 0, Limits.MAX_READING_BACKUP_DAY_PROGRESS, "每日明细进度",
                )
                dayBooks.add(ReadingBackupDayBook(date, name, seconds, progress, bookId))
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
                val bookId = optionalBookId(item, "进度基线")
                if (!seen.add(bookId?.let { "id:$it" } ?: "name:$name")) {
                    throw BackupFormatException("进度基线重复：$name")
                }
                val percent = requireInt(item, "percent", 0, 100, "进度基线百分比")
                lastPercent.add(StatsLastPercent(name, percent, bookId))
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
        return StatsBackup(total, days.sortedBy { it.date },
            books.sortedWith(compareBy({ it.bookId.orEmpty() }, { it.name })),
            dayBooks.sortedWith(compareBy({ it.date }, { it.bookId.orEmpty() }, { it.name })),
            lastPercent.sortedWith(compareBy({ it.bookId.orEmpty() }, { it.name })))
    }

    private fun optionalBookId(item: JSONObject, label: String): String? {
        val value = BackupJson.optionalString(item, "bookId", "$label 书籍身份", 128)?.trim()
        if (value != null && value.isEmpty()) throw BackupFormatException("$label 书籍身份为空")
        return value?.takeIf { it.isNotEmpty() }
    }
}
