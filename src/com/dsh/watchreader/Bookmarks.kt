package com.dsh.watchreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** 每本书最多 50 个书签，按章节/字符偏移去重并排序。 */
object Bookmarks {
    const val MAX = Limits.MAX_BOOKMARKS
    private const val NEAR = 20
    private val order = compareBy<Bookmark>({ it.chapter }, { it.offset }, { it.createdAt })

    @JvmStatic
    fun list(c: Context?, book: String?): MutableList<Bookmark> {
        val bookmarks = mutableListOf<Bookmark>()
        try {
            val json = Prefs.bookmarksJson(c, book) ?: return bookmarks
            val array = JSONArray(json)
            for (index in 0 until array.length()) {
                if (bookmarks.size >= MAX) break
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
                        item.optLong("at", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
        bookmarks.sortWith(order)
        return bookmarks
    }

    @JvmStatic
    fun count(c: Context?, book: String?): Int = list(c, book).size

    @JvmStatic
    fun hasNear(c: Context?, book: String?, chapter: Int, offset: Int): Boolean =
        list(c, book).any { it.chapter == chapter && abs(it.offset - offset) <= NEAR }

    @JvmStatic
    @Synchronized
    fun add(c: Context?, book: String?, b: Bookmark?): Boolean {
        val bookmarks = list(c, book)
        if (b == null) {
            // The Java save loop serializes an empty array when its only entry is null.
            if (bookmarks.isNotEmpty()) throw NullPointerException()
            Prefs.setBookmarksJson(c, book, "[]")
            return true
        }
        if (bookmarks.any { it.chapter == b.chapter && abs(it.offset - b.offset) <= NEAR }) return false
        if (bookmarks.size >= MAX) return false
        bookmarks.add(b)
        save(c, book, bookmarks)
        return true
    }

    @JvmStatic
    @Synchronized
    fun remove(c: Context?, book: String?, chapter: Int, offset: Int) {
        val bookmarks = list(c, book)
        bookmarks.removeAll { it.chapter == chapter && it.offset == offset }
        save(c, book, bookmarks)
    }

    @JvmStatic
    @Synchronized
    fun clear(c: Context?, book: String?) = Prefs.clearBookmarks(c, book)

    private fun save(c: Context?, book: String?, bookmarks: MutableList<Bookmark>) {
        bookmarks.sortWith(order)
        val array = JSONArray()
        try {
            for (bookmark in bookmarks) {
                val item = JSONObject()
                    .put("ch", bookmark.chapter)
                    .put("of", bookmark.offset)
                    .put("pc", bookmark.percent)
                    .put("ti", bookmark.title)
                    .put("sn", bookmark.snippet)
                    .put("at", bookmark.createdAt)
                array.put(item)
            }
        } catch (_: Exception) {
        }
        Prefs.setBookmarksJson(c, book, array.toString())
    }
}
