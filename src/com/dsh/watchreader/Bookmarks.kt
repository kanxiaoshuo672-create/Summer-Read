package com.dsh.watchreader

import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReaderRepository
import com.dsh.watchreader.data.Limits
import android.content.Context
import com.dsh.watchreader.data.preferences.ReaderStores

/**
 * 书签的旧静态门面。实际解析与持久化在 BookmarkDataStore，调用方逐步迁移到
 * ViewModel/Repository 后可删除本对象。
 */
@Deprecated(
    message = "兼容旧调用；新代码请使用 ReaderRepository / BookmarkStore",
    replaceWith = ReplaceWith("BookmarkStore"),
)
object Bookmarks {
    const val MAX = Limits.MAX_BOOKMARKS

    private fun store(c: Context?) = ReaderStores(checkNotNull(c).applicationContext).bookmarks

    @JvmStatic
    fun list(c: Context?, book: String?): MutableList<Bookmark> = store(c).list(checkNotNull(book))

    @JvmStatic
    fun count(c: Context?, book: String?): Int = store(c).count(checkNotNull(book))

    @JvmStatic
    fun hasNear(c: Context?, book: String?, chapter: Int, offset: Int): Boolean =
        store(c).hasNear(checkNotNull(book), chapter, offset)

    @JvmStatic
    fun add(c: Context?, book: String?, b: Bookmark?): Boolean {
        if (b == null) {
            // 兼容旧 Java 保存循环：空数组时序列化空列表。
            if (list(c, book).isNotEmpty()) throw NullPointerException()
            store(c).clear(checkNotNull(book))
            return true
        }
        return store(c).add(checkNotNull(book), b)
    }

    @JvmStatic
    fun remove(c: Context?, book: String?, chapter: Int, offset: Int) {
        store(c).remove(checkNotNull(book), chapter, offset)
    }

    @JvmStatic
    fun clear(c: Context?, book: String?) {
        store(c).clear(checkNotNull(book))
    }
}
