package com.dsh.watchreader.repository

import android.content.Context
import android.net.Uri
import com.dsh.watchreader.BookSearch
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.ReadingDays
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.BookFileCoordinator
import com.dsh.watchreader.data.BookImport
import com.dsh.watchreader.data.preferences.BookmarkDataStore
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingCollectionsStore
import com.dsh.watchreader.data.preferences.ReadingProgressStore
import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore
import com.dsh.watchreader.data.preferences.ShelfDataStore
import com.dsh.watchreader.data.preferences.WordCountDataStore
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.engine.ReadingEngine
import kotlinx.coroutines.CancellationException
import java.io.FileNotFoundException
import java.io.IOException

internal class CatalogRepository(
    private val app: Context,
    private val files: BookFiles,
    private val reading: ReadingStateStore,
    private val shelfData: ShelfDataStore,
    private val wordCounts: WordCountDataStore,
    private val bookmarks: BookmarkStore,
) : BookCatalog, BookSearchStore, TransferBookStore {
    override fun bookExists(name: String) = files.find(name) != null
    override fun bookSize(name: String) = files.find(name)?.let(BookFileCoordinator::size) ?: 0L

    override fun cachedWordCount(name: String): Long? {
        val file = files.find(name) ?: return null
        val stored = wordCounts.read(name) ?: return null
        val parts = stored.split('|')
        if (parts.size != 3) return null
        val size = parts[0].toLongOrNull() ?: return null
        val modified = parts[1].toLongOrNull() ?: return null
        val count = parts[2].toLongOrNull() ?: return null
        return count.takeIf { size == file.length() && modified == file.lastModified() }
    }

    override fun countWords(name: String): Long? {
        val count = try {
            val book = openBook(name)
            try {
                book.charCount()
            } finally {
                book.close()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLog.d("BookFiles", "word count failed ${AppLog.errorClass(error)}")
            return null
        }
        cacheWordCount(name, count)
        return count
    }

    override fun cacheWordCount(name: String, count: Long) {
        val file = files.find(name) ?: return
        wordCounts.write(name, "${file.length()}|${file.lastModified()}|$count")
    }

    override fun epubTitle(name: String): String? {
        val book = openBook(name)
        return try {
            book.title().trim { it <= ' ' }.takeIf { it.isNotEmpty() }
        } finally {
            book.close()
        }
    }

    override fun bookSeconds(name: String): Int = reading.bookSeconds(name)

    override fun books() = files.list().map { file ->
        val name = file.name
        ShelfBook(name, shelfData.pinned(name), reading.progress(name), reading.bookSeconds(name))
    }

    override fun openBook(name: String) = ReadingEngine.open(files.find(name) ?: throw FileNotFoundException(name))

    override fun searchBook(name: String, query: String): List<BookSearch.Result> {
        val book = openBook(name)
        return try {
            BookSearch.search(book, query) { Thread.currentThread().isInterrupted }
        } finally {
            book.close()
        }
    }

    override fun setPinned(name: String, pinned: Boolean) = shelfData.setPinned(name, pinned)

    override fun deleteBook(name: String): Boolean {
        val file = files.find(name) ?: return false
        if (!BookFileCoordinator.delete(file)) return false
        wordCounts.remove(name)
        onBookDeleted(name)
        return true
    }

    override fun onBookDeleted(name: String) {
        bookmarks.clearBookmarks(name)
        reading.clearResume(name)
    }

    override fun booksDirectory() = files.directory()

    override fun transferPage(): String? = try {
        app.assets.open("transfer.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (error: IOException) {
        AppLog.d("BookFiles", "transfer page unavailable ${AppLog.errorClass(error)}")
        null
    }
}

internal class ReadingProgressRepository(
    private val files: BookFiles,
    private val progress: ReadingProgressStore,
    private val sessions: ReadingSessionStore,
    private val statistics: ReadingStatisticsStore,
) : ReadingStateStore {
    override fun resumeBook(): String? =
        sessions.resumeBook()?.takeIf { files.find(it) != null }

    override fun clearResume(name: String) {
        sessions.clearResume(name)
    }

    override fun progress(name: String): ReadingProgress {
        val value = progress.read(name)
        return ReadingProgress(value.chapter, value.offset, value.percent, value.title, value.lastRead)
    }

    override fun saveProgress(
        name: String,
        chapter: Int,
        offset: Int,
        percent: Int,
        title: String?,
        durable: Boolean,
    ): Boolean = progress.save(name, chapter, offset, percent, title, durable = durable)

    override fun bookSeconds(name: String): Int = statistics.bookSeconds(name)
}

internal class BookmarkRepository(private val store: BookmarkDataStore) : BookmarkStore {
    override fun bookmarks(name: String): List<Bookmark> = store.list(name)
    override fun hasBookmark(name: String, chapter: Int, offset: Int) = store.hasNear(name, chapter, offset)
    override fun addBookmark(name: String, bookmark: Bookmark) = store.add(name, bookmark)
    override fun removeBookmark(name: String, chapter: Int, offset: Int) = store.remove(name, chapter, offset)
    override fun clearBookmarks(name: String) = store.clear(name)
}

internal class ReadingCollectionRepository(
    private val store: ReadingCollectionsStore,
) : ReadingCollectionSource {
    override fun collections(): List<ReadingCollection> = store.list()
    override fun collectionOf(book: String): ReadingCollection? = store.collectionOf(book)
    override fun assign(book: String, collection: String?): Boolean = store.assign(book, collection)
    override fun autoIgnored(): Set<String> = store.autoIgnored()
    override fun setAutoIgnored(book: String, ignored: Boolean) = store.setAutoIgnored(book, ignored)
}

internal class ReadingStatsRepository(private val store: com.dsh.watchreader.data.preferences.ReadingStatisticsStore) : ReadingStatisticsSource {
    override fun totalSeconds() = store.totalSeconds()
    override fun weekSecondsByDay() = store.weekSecondsByDay()
    override fun todayIndex() = ReadingDays.todayIndex()
    override fun dayBookStats() = store.dayBookStats()
}

internal class BookImportRepository(private val app: Context, private val files: BookFiles) : BookImportStore {
    override fun newImport(): BookImportStore.ImportBatch {
        val session = BookImport(app, files).Session()
        return object : BookImportStore.ImportBatch {
            override fun cancel() = session.cancel()
            override suspend fun run(
                tree: Uri?, uris: List<Uri>, progress: suspend (Int, Int, String) -> Unit,
                keepBoth: suspend (String) -> Boolean,
            ) = session.run(tree, uris, progress, keepBoth).let { ImportResult(it.saved, it.total, it.oversize) }
        }
    }
}

internal class ShelfPreferencesRepository(
    private val shelf: com.dsh.watchreader.data.ShelfPreferences,
) : ShelfPreferencesStore {
    override var shelfQuery: String
        get() = shelf.query
        set(value) { shelf.query = value }
    override var shelfOrder: List<String>
        get() = shelf.order
        set(value) { shelf.order = value }
}
