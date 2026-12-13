package com.dsh.watchreader.backup

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.backup.BackupIdentityCodec.encodeIdentity
import com.dsh.watchreader.backup.BackupIdentityCodec.parseIdentity
import com.dsh.watchreader.backup.BackupJson.parseObject
import com.dsh.watchreader.backup.BackupJson.optionalArray
import com.dsh.watchreader.backup.BackupJson.requireString
import com.dsh.watchreader.backup.BackupJson.requireInt
import com.dsh.watchreader.backup.BackupJson.optionalString
import com.dsh.watchreader.backup.BackupJson.optionalLong
import com.dsh.watchreader.backup.BackupJson.BACKUP_ID
import org.json.JSONArray
import org.json.JSONObject

/** 书签与待匹配书签的编解码。 */
internal object FullBackupBookmarksCodec {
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

}
