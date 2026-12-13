package com.dsh.watchreader.backup

import com.dsh.watchreader.data.preferences.ReadingCollectionsCodec
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.backup.BackupIdentityCodec.encodeIdentity
import com.dsh.watchreader.backup.BackupIdentityCodec.parseIdentity
import com.dsh.watchreader.backup.BackupJson.parseObject
import com.dsh.watchreader.backup.BackupJson.requireArray
import com.dsh.watchreader.backup.BackupJson.optionalString
import com.dsh.watchreader.backup.BackupJson.optionalArray
import com.dsh.watchreader.backup.BackupJson.requireString
import com.dsh.watchreader.backup.BackupJson.optionalBool
import com.dsh.watchreader.backup.BackupJson.validateBookName
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** 书架、合集与自动合并豁免的编解码。 */
internal object FullBackupShelfCodec {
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

}
