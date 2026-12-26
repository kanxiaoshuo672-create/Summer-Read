package com.dsh.watchreader.repository

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.preferences.BookmarkDataStore

/** 书签仓储：只做 Store 与领域契约之间的读写转换。 */
internal class BookmarkRepository(private val store: BookmarkDataStore) : BookmarkStore {
    override fun bookmarks(name: String): List<Bookmark> = store.list(name)
    override fun hasBookmark(name: String, chapter: Int, offset: Int) = store.hasNear(name, chapter, offset)
    override fun addBookmark(name: String, bookmark: Bookmark) = store.add(name, bookmark)
    override fun removeBookmark(name: String, chapter: Int, offset: Int) = store.remove(name, chapter, offset)
    override fun clearBookmarks(name: String) = store.clear(name)
}
