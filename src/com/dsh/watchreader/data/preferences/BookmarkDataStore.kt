package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Limits
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * 每本书书签的唯一数据入口；JSON 格式与旧版 Prefs 完全一致。
 *
 * 书签是一个键内的 JSON 数组，读写在同一把锁内完成，避免添加/删除互相覆盖。
 */
internal class BookmarkDataStore(private val access: PreferenceAccess) {
    fun list(book: String): MutableList<Bookmark> {
        val bookmarks = ArrayList<Bookmark>()
        try {
            val json = access.read {
                it.getString(ReadingPreferenceKeys.BOOKMARK_PREFIX + book, "[]")
            } ?: return bookmarks
            val array = JSONArray(json)
            for (index in 0 until array.length()) {
                if (bookmarks.size >= Limits.MAX_BOOKMARKS) break
                val item = array.optJSONObject(index) ?: continue
                val chapter = item.optInt("ch", -1)
                val offset = item.optInt("of", -1)
                if (chapter < 0 || offset < 0) continue
                bookmarks.add(
                    Bookmark(
                        chapter,
                        offset,
                        item.optInt("pc", 0),
                        item.optString("ti", "").take(Limits.MAX_BOOKMARK_TITLE),
                        item.optString("sn", "").take(Limits.MAX_BOOKMARK_SNIPPET),
                        item.optLong("at", 0L),
                    ),
                )
            }
        } catch (_: Exception) {
            bookmarks.clear()
        }
        bookmarks.sortWith(ORDER)
        return bookmarks
    }

    fun hasNear(book: String, chapter: Int, offset: Int): Boolean =
        list(book).any { it.chapter == chapter && abs(it.offset - offset) <= NEAR }

    fun add(book: String, bookmark: Bookmark): Boolean {
        var added = false
        access.transaction { prefs, editor ->
            val current = decode(prefs.getString(ReadingPreferenceKeys.BOOKMARK_PREFIX + book, null))
            if (current.any { it.chapter == bookmark.chapter && abs(it.offset - bookmark.offset) <= NEAR }) {
                return@transaction
            }
            if (current.size >= Limits.MAX_BOOKMARKS) return@transaction
            current.add(bookmark)
            editor.putString(ReadingPreferenceKeys.BOOKMARK_PREFIX + book, encode(current))
            added = true
        }
        return added
    }

    fun remove(book: String, chapter: Int, offset: Int) {
        access.transaction { prefs, editor ->
            val current = decode(prefs.getString(ReadingPreferenceKeys.BOOKMARK_PREFIX + book, null))
            current.removeAll { it.chapter == chapter && it.offset == offset }
            editor.putString(ReadingPreferenceKeys.BOOKMARK_PREFIX + book, encode(current))
        }
    }

    fun clear(book: String) {
        access.apply { it.remove(ReadingPreferenceKeys.BOOKMARK_PREFIX + book) }
    }

    fun count(book: String): Int = list(book).size

    private fun decode(raw: String?): MutableList<Bookmark> {
        if (raw.isNullOrBlank()) return ArrayList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<Bookmark>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val chapter = item.optInt("ch", -1)
                val offset = item.optInt("of", -1)
                if (chapter < 0 || offset < 0) continue
                result.add(
                    Bookmark(
                        chapter,
                        offset,
                        item.optInt("pc", 0),
                        item.optString("ti", "").take(Limits.MAX_BOOKMARK_TITLE),
                        item.optString("sn", "").take(Limits.MAX_BOOKMARK_SNIPPET),
                        item.optLong("at", 0L),
                    ),
                )
            }
            result
        } catch (_: Exception) {
            ArrayList()
        }
    }

    private fun encode(bookmarks: List<Bookmark>): String {
        val sorted = bookmarks.sortedWith(ORDER)
        val array = JSONArray()
        for (bookmark in sorted) {
            array.put(
                JSONObject()
                    .put("ch", bookmark.chapter)
                    .put("of", bookmark.offset)
                    .put("pc", bookmark.percent)
                    .put("ti", bookmark.title)
                    .put("sn", bookmark.snippet)
                    .put("at", bookmark.createdAt),
            )
        }
        return array.toString()
    }

    private companion object {
        const val NEAR = 20
        val ORDER = compareBy<Bookmark>({ it.chapter }, { it.offset }, { it.createdAt })
    }
}
