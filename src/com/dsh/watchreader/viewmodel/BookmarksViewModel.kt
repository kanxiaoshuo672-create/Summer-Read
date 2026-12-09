package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.BookmarkStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class BookmarksViewModel(private val catalog: BookCatalog, private val store: BookmarkStore) : ViewModel() {
    data class BookGroup(val name: String, val lastRead: Long, val bookmarks: List<Bookmark>)
    data class State(val groups: List<BookGroup> = emptyList(), val selectedName: String? = null) {
        val selectedGroup get() = groups.firstOrNull { it.name == selectedName }
        val count get() = groups.sumOf { it.bookmarks.size }
    }

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun refresh() {
        val groups = catalog.books().mapNotNull { book ->
            val bookmarks = store.bookmarks(book.name)
            if (bookmarks.isEmpty()) null else BookGroup(book.name, book.progress.lastRead, bookmarks)
        }.sortedWith(compareByDescending<BookGroup> { it.lastRead }.thenBy { it.name })
        val selected = state.value.selectedName?.takeIf { name -> groups.any { it.name == name } }
        mutableState.value = State(groups, selected)
    }

    fun select(name: String?) {
        mutableState.value = state.value.copy(selectedName = name)
    }

    fun bookExists(name: String) = catalog.bookExists(name)

    fun remove(name: String, bookmark: Bookmark) {
        store.removeBookmark(name, bookmark.chapter, bookmark.offset)
        refresh()
    }
}

internal class BookBookmarkViewModel(private val store: BookmarkStore, private val name: String) : ViewModel() {
    private val mutableState = MutableStateFlow<List<Bookmark>>(emptyList())
    val state = mutableState.asStateFlow()

    fun refresh() { mutableState.value = store.bookmarks(name) }

    fun remove(bookmark: Bookmark) {
        store.removeBookmark(name, bookmark.chapter, bookmark.offset)
        refresh()
    }
}
