package com.dsh.link

import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal data class LinkDayReading(
    val date: String,
    val seconds: Int,
)

internal data class LinkBookReading(
    val name: String,
    val bookId: String,
    val seconds: Int,
)

internal data class LinkDayBookReading(
    val date: String,
    val name: String,
    val bookId: String,
    val seconds: Int,
    val progress: Int,
)

/** 从 Summer Read 备份里读出的阅读时长快照，与备份文件一起留在 Summer Link 本机。 */
internal data class LinkReadingSnapshot(
    val backupName: String,
    val backupCreatedAt: Long,
    val backupCreatedAtText: String,
    val appVersion: String,
    val timeZone: String,
    val categories: List<String>,
    val archiveSize: Long,
    val receivedAt: Long,
    val totalSeconds: Int,
    val days: List<LinkDayReading>,
    val books: List<LinkBookReading>,
    val dayBooks: List<LinkDayBookReading>,
    /** 自定义备份可能不含阅读时长；此时仍保存 ZIP，但不覆盖最近阅读记录。 */
    val hasStats: Boolean = true,
) {
    val zone: ZoneId
        get() = runCatching { ZoneId.of(timeZone) }.getOrDefault(ZoneId.systemDefault())

    fun encode(): String = JSONObject().apply {
        put("backupName", backupName)
        put("backupCreatedAt", backupCreatedAt)
        put("backupCreatedAtText", backupCreatedAtText)
        put("appVersion", appVersion)
        put("timeZone", timeZone)
        put("categories", JSONArray(categories))
        put("archiveSize", archiveSize)
        put("receivedAt", receivedAt)
        put("totalSeconds", totalSeconds)
        put("days", JSONArray().apply {
            for (day in days) put(JSONObject().put("date", day.date).put("seconds", day.seconds))
        })
        put("books", JSONArray().apply {
            for (book in books) {
                put(
                    JSONObject()
                        .put("name", book.name)
                        .put("bookId", book.bookId)
                        .put("seconds", book.seconds),
                )
            }
        })
        put("dayBooks", JSONArray().apply {
            for (entry in dayBooks) {
                put(
                    JSONObject()
                        .put("date", entry.date)
                        .put("name", entry.name)
                        .put("bookId", entry.bookId)
                        .put("seconds", entry.seconds)
                        .put("progress", entry.progress),
                )
            }
        })
        put("hasStats", hasStats)
    }.toString()

    companion object {
        /** 只读取自己写出的规范化快照；损坏时返回 null，界面显示空状态。 */
        fun decode(text: String): LinkReadingSnapshot? = runCatching {
            val root = JSONObject(text)
            LinkReadingSnapshot(
                backupName = root.optString("backupName"),
                backupCreatedAt = root.optLong("backupCreatedAt"),
                backupCreatedAtText = root.optString("backupCreatedAtText"),
                appVersion = root.optString("appVersion"),
                timeZone = root.optString("timeZone"),
                categories = root.optJSONArray("categories")?.let(::strings).orEmpty(),
                archiveSize = root.optLong("archiveSize"),
                receivedAt = root.optLong("receivedAt"),
                totalSeconds = root.optInt("totalSeconds").coerceAtLeast(0),
                days = root.optJSONArray("days")?.let(::days).orEmpty(),
                books = root.optJSONArray("books")?.let(::books).orEmpty(),
                dayBooks = root.optJSONArray("dayBooks")?.let(::dayBooks).orEmpty(),
                hasStats = if (root.has("hasStats")) root.optBoolean("hasStats", true) else true,
            )
        }.getOrNull()

        private fun strings(array: JSONArray): List<String> =
            (0 until array.length()).mapNotNull { index ->
                array.optString(index, "").takeIf { it.isNotBlank() }
            }

        private fun days(array: JSONArray): List<LinkDayReading> =
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val date = item.optString("date")
                if (date.isBlank()) return@mapNotNull null
                LinkDayReading(date, item.optInt("seconds").coerceAtLeast(0))
            }

        private fun books(array: JSONArray): List<LinkBookReading> =
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val name = item.optString("name")
                if (name.isBlank()) return@mapNotNull null
                LinkBookReading(
                    name = name,
                    bookId = item.optString("bookId"),
                    seconds = item.optInt("seconds").coerceAtLeast(0),
                )
            }

        private fun dayBooks(array: JSONArray): List<LinkDayBookReading> =
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val date = item.optString("date")
                val name = item.optString("name")
                if (date.isBlank() || name.isBlank()) return@mapNotNull null
                LinkDayBookReading(
                    date = date,
                    name = name,
                    bookId = item.optString("bookId"),
                    seconds = item.optInt("seconds").coerceAtLeast(0),
                    progress = item.optInt("progress").coerceAtLeast(0),
                )
            }
    }
}
