package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.backup.BackupIdentityCodec.encodeIdentity
import com.dsh.watchreader.backup.BackupIdentityCodec.parseIdentity
import com.dsh.watchreader.backup.BackupJson.parseObject
import com.dsh.watchreader.backup.BackupJson.optionalArray
import com.dsh.watchreader.backup.BackupJson.requireInt
import com.dsh.watchreader.backup.BackupJson.optionalString
import com.dsh.watchreader.backup.BackupJson.optionalLong
import com.dsh.watchreader.backup.BackupJson.optionalBool
import com.dsh.watchreader.backup.BackupJson.requireString
import com.dsh.watchreader.backup.BackupJson.validateBookName
import com.dsh.watchreader.backup.BackupJson.CLOCK_SKEW_MS
import com.dsh.watchreader.backup.BackupJson.BACKUP_ID
import org.json.JSONArray
import org.json.JSONObject

/** 阅读进度、最近阅读与待匹配进度的编解码。 */
internal object FullBackupProgressCodec {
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

}
