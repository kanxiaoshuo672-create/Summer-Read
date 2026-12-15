package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.ReadingDuration
import org.json.JSONArray
import org.json.JSONObject

/** 统一备份 JSON / CSV 序列化。纯逻辑，可在 JVM 单元测试中直接使用。 */
internal object ReadingBackupExporter {
    fun toJson(
        backup: ReadingBackup,
        appVersion: String? = null,
        platform: String = "android",
    ): String {
        val root = JSONObject()
            .put("app", ReadingBackupFormat.APP_NAME)
            .put("format", backup.format)
        backup.backupId?.let { root.put("backupId", it) }
        root.put("exportedAt", backup.exportedAt)
        backup.exportedAtText?.let { root.put("exportedAtText", it) }
        backup.timeZone?.let { root.put("timeZone", it) }
        root.put("generator", JSONObject()
            .put("versionName", appVersion ?: "unknown")
            .put("platform", platform)
            .put("fingerprintAlgorithm", ReadingBackupFormat.FINGERPRINT_ALGORITHM))
        root.put("totalSeconds", backup.totalSeconds)
        root.put("days", JSONArray().also { array ->
            for (day in backup.days) {
                array.put(JSONObject().put("date", day.date).put("seconds", day.seconds))
            }
        })
        root.put("books", JSONArray().also { array ->
            for (book in backup.books) array.put(bookJson(book, includeProgress = true))
        })
        if (backup.dayBooks.isNotEmpty()) {
            root.put("dayBooks", JSONArray().also { array ->
                for (detail in backup.dayBooks) {
                    array.put(
                        JSONObject()
                            .put("date", detail.date)
                            .put("name", detail.name)
                            .put("seconds", detail.seconds)
                            .put("progress", detail.progress)
                            .also { item ->
                                if (!detail.bookId.isNullOrBlank()) item.put("bookId", detail.bookId)
                            },
                    )
                }
            })
        }
        backup.lastBook?.let { last ->
            val item = JSONObject().put("name", last.name)
            last.progress?.let { item.put("progress", progressJson(it)) }
            root.put("lastBook", item)
        }
        backup.collections?.let { collections ->
            root.put("collections", JSONArray().also { array ->
                for (collection in collections) {
                    array.put(JSONObject().put("name", collection.name).put("books", JSONArray().also { books ->
                        for (book in collection.books) books.put(book)
                    }))
                }
            })
        }
        if (backup.pending.isNotEmpty()) {
            root.put("pending", JSONArray().also { array ->
                for (pending in backup.pending) array.put(pendingJson(pending))
            })
        }
        return root.toString(2)
    }

    fun csv(days: Map<String, Int>, books: Map<String, Int>, totalSeconds: Int): String = buildString {
        append('\uFEFF')
        append("type,name,seconds,duration\r\n")
        append("total,,").append(totalSeconds).append(',')
            .append(duration(totalSeconds)).append("\r\n")
        for ((date, seconds) in days.toSortedMap()) appendCsvRow("day", date, seconds)
        for ((name, seconds) in books.toSortedMap()) appendCsvRow("book", name, seconds)
    }

    private fun StringBuilder.appendCsvRow(type: String, name: String, seconds: Int) {
        append(type).append(',').append('"').append(name.replace("\"", "\"\"")).append('"')
            .append(',').append(seconds).append(',').append(duration(seconds)).append("\r\n")
    }

    private fun bookJson(book: ReadingBackupBook, includeProgress: Boolean): JSONObject =
        JSONObject().apply {
            put("name", book.name)
            book.format?.let { put("format", it) }
            book.sizeBytes?.let { put("sizeBytes", it) }
            book.contentFingerprint?.let { put("contentFingerprint", it) }
            put("seconds", book.seconds)
            book.bookId?.takeIf { it.isNotBlank() }?.let { put("bookId", it) }
            if (includeProgress) book.progress?.let { put("progress", progressJson(it)) }
        }

    private fun progressJson(progress: ReadingBackupProgress): JSONObject = JSONObject()
        .put("chapter", progress.chapter)
        .put("offset", progress.offset)
        .put("percent", progress.percent)
        .put("chapterTitle", progress.chapterTitle)
        .put("lastReadAt", progress.lastReadAt)

    private fun pendingJson(pending: ReadingBackupPending): JSONObject = JSONObject().apply {
        put("name", pending.name)
        pending.format?.let { put("format", it) }
        pending.sizeBytes?.let { put("sizeBytes", it) }
        pending.contentFingerprint?.let { put("contentFingerprint", it) }
        put("progress", progressJson(pending.progress))
        put("reason", pending.reason.wireName())
        pending.backupId?.let { put("backupId", it) }
        if (pending.importedAt > 0) put("importedAt", pending.importedAt)
    }

    fun pendingJsonArray(pending: List<ReadingBackupPending>): String {
        if (pending.isEmpty()) return ""
        val array = JSONArray()
        for (item in pending) array.put(pendingJson(item))
        return array.toString()
    }

    fun duration(seconds: Int): String = ReadingDuration.duration(seconds)

    fun checkSize(json: String) {
        if (json.toByteArray(Charsets.UTF_8).size > Limits.MAX_READING_BACKUP_BYTES) {
            throw ReadingBackupException("阅读数据过多，备份文件超过大小上限")
        }
    }
}
