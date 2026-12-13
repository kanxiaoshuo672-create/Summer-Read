package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.data.Limits
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** 手动合集：一个系列名 + 用户归入的书籍文件名。顺序按创建/追加稳定。 */
internal data class ReadingCollection(
    val name: String,
    val books: List<String>,
)

/** 合集数据的 JSON 编解码；存储与备份共用同一份格式。 */
internal object ReadingCollectionsCodec {
    fun encode(collections: List<ReadingCollection>): String = JSONArray().also { array ->
        for (collection in collections) {
            array.put(
                JSONObject()
                    .put("name", collection.name)
                    .put("books", JSONArray().also { books ->
                        for (book in collection.books) books.put(book)
                    }),
            )
        }
    }.toString()

    /** 宽松解码：单个坏条目只丢弃该条，不阻断整份阅读数据。 */
    fun decode(raw: String?): List<ReadingCollection> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<ReadingCollection>()
            val seen = HashSet<String>()
            for (index in 0 until minOf(array.length(), Limits.MAX_COLLECTIONS)) {
                val item = array.optJSONObject(index) ?: continue
                val name = item.optString("name", "").trim()
                if (normalizeName(name) != name) continue
                val booksJson = item.optJSONArray("books") ?: continue
                val books = ArrayList<String>()
                for (bookIndex in 0 until minOf(booksJson.length(), Limits.MAX_COLLECTION_BOOKS)) {
                    val book = booksJson.optString(bookIndex, "")
                    if (book.isBlank() || book in books) continue
                    books.add(book)
                }
                if (books.isEmpty()) continue
                val key = name.lowercase(Locale.ROOT)
                if (!seen.add(key)) continue
                result.add(ReadingCollection(name, books))
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 合法合集名返回去掉首尾空白后的值，否则返回 null。 */
    fun normalizeName(raw: String?): String? {
        val name = raw?.trim().orEmpty()
        if (name.isEmpty() || name.length > Limits.MAX_COLLECTION_NAME) return null
        if (name.any { it < ' ' }) return null
        return name
    }
}

/**
 * 手动合集与“自动合并豁免”的唯一写入入口。
 *
 * 存储在一个 JSON 键里，读改写走同一个 [PreferenceAccess] 事务锁；与阅读时长、
 * 进度共享 reader 文件，备份恢复时也按同一个键替换。
 */
internal data class ReadingCollectionsSnapshot(
    val collections: List<ReadingCollection>,
    val autoIgnored: Set<String>,
)

internal class ReadingCollectionsStore(private val access: PreferenceAccess) {
    fun list(): List<ReadingCollection> = access.read {
        ReadingCollectionsCodec.decode(it.getString(ReadingPreferenceKeys.COLLECTIONS, null))
    }

    /** 合集与自动合并豁免同在一个 reader 文件，一次读锁取齐。 */
    fun snapshot(): ReadingCollectionsSnapshot = access.read { prefs ->
        ReadingCollectionsSnapshot(
            collections = ReadingCollectionsCodec.decode(prefs.getString(ReadingPreferenceKeys.COLLECTIONS, null)),
            autoIgnored = decodeNames(prefs.getString(ReadingPreferenceKeys.AUTO_IGNORE, null)),
        )
    }

    fun collectionOf(book: String): ReadingCollection? =
        list().firstOrNull { book in it.books }

    /** 把书归入合集；[collection] 为 null 表示移出。返回是否确认写入。 */
    fun assign(book: String, collection: String?): Boolean {
        val name = collection?.let(ReadingCollectionsCodec::normalizeName)
        if (collection != null && name == null) return false
        return access.transaction { prefs, editor ->
            val current = ReadingCollectionsCodec.decode(prefs.getString(ReadingPreferenceKeys.COLLECTIONS, null))
            val stripped = current.map { it.copy(books = it.books.filterNot { member -> member == book }) }
            val next = if (name == null) {
                stripped
            } else {
                val index = stripped.indexOfFirst { it.name.equals(name, ignoreCase = true) }
                if (index >= 0) {
                    stripped.toMutableList().also {
                        it[index] = it[index].copy(books = it[index].books + book)
                    }
                } else {
                    stripped + ReadingCollection(name, listOf(book))
                }
            }
            editor.putString(
                ReadingPreferenceKeys.COLLECTIONS,
                ReadingCollectionsCodec.encode(next.filter { it.books.isNotEmpty() }),
            )
        }
    }

    /**
     * 批量移出合集：一次读取、一次解码、一次编码、一次提交。
     *
     * 目标书会从所有手动合集里移除，空合集同时清理；重复成员或不存在的成员是
     * 无害的 no-op。返回真实 commit 结果，false 时调用方不能提交本地快照。
     */
    fun removeFromCollections(books: Collection<String>): Boolean {
        val targets = books.filterTo(HashSet()) { it.isNotBlank() }
        if (targets.isEmpty()) return true
        return access.transaction { prefs, editor ->
            val current = ReadingCollectionsCodec.decode(prefs.getString(ReadingPreferenceKeys.COLLECTIONS, null))
            val next = current
                .map { collection -> collection.copy(books = collection.books.filterNot { it in targets }) }
                .filter { it.books.isNotEmpty() }
            if (next != current) {
                editor.putString(ReadingPreferenceKeys.COLLECTIONS, ReadingCollectionsCodec.encode(next))
            }
        }
    }

    fun autoIgnored(): Set<String> = access.read { prefs ->
        decodeNames(prefs.getString(ReadingPreferenceKeys.AUTO_IGNORE, null))
    }

    /** 备份恢复：整体替换手动合集与自动合并豁免；只碰这两个键。 */
    fun replaceAll(collections: List<ReadingCollection>, autoIgnored: Set<String>): Boolean =
        access.transaction { _, editor ->
            val valid = collections.filter { it.books.isNotEmpty() }
            if (valid.isEmpty()) editor.remove(ReadingPreferenceKeys.COLLECTIONS)
            else editor.putString(ReadingPreferenceKeys.COLLECTIONS, ReadingCollectionsCodec.encode(valid))
            if (autoIgnored.isEmpty()) editor.remove(ReadingPreferenceKeys.AUTO_IGNORE)
            else editor.putString(ReadingPreferenceKeys.AUTO_IGNORE, encodeNames(autoIgnored))
        }

    fun setAutoIgnored(book: String, ignored: Boolean) {
        access.transaction { prefs, editor ->
            val current = decodeNames(prefs.getString(ReadingPreferenceKeys.AUTO_IGNORE, null))
            val next = if (ignored) current + book else current - book
            if (next.isEmpty()) {
                editor.remove(ReadingPreferenceKeys.AUTO_IGNORE)
            } else {
                editor.putString(ReadingPreferenceKeys.AUTO_IGNORE, encodeNames(next))
            }
        }
    }

    /**
     * 批量设置自动合并豁免：所有目标书得到同一状态，且只 commit 一次。
     * 返回真实 commit 结果；失败时原数据不变，由调用方重新读取。
     */
    fun setAutoIgnored(books: Collection<String>, ignored: Boolean): Boolean {
        val targets = books.asSequence().filter { it.isNotBlank() }.distinct().toList()
        if (targets.isEmpty()) return true
        return access.transaction { prefs, editor ->
            val current = decodeNames(prefs.getString(ReadingPreferenceKeys.AUTO_IGNORE, null))
            val next = if (ignored) current + targets else current - targets.toSet()
            if (next == current) return@transaction
            if (next.isEmpty()) {
                editor.remove(ReadingPreferenceKeys.AUTO_IGNORE)
            } else {
                editor.putString(ReadingPreferenceKeys.AUTO_IGNORE, encodeNames(next))
            }
        }
    }

    private fun decodeNames(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return try {
            val array = JSONArray(raw)
            val result = LinkedHashSet<String>()
            for (index in 0 until minOf(array.length(), Limits.MAX_COLLECTION_BOOKS)) {
                val name = array.optString(index, "")
                if (name.isNotBlank()) result.add(name)
            }
            result
        } catch (_: Exception) {
            emptySet()
        }
    }

    private fun encodeNames(names: Set<String>): String = JSONArray().also { array ->
        for (name in names) array.put(name)
    }.toString()
}
