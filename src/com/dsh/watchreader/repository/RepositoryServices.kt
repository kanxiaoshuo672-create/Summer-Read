package com.dsh.watchreader.repository

import android.content.Context
import android.net.Uri
import com.dsh.watchreader.BookSearch
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Bookmarks
import com.dsh.watchreader.Limits
import com.dsh.watchreader.Prefs
import com.dsh.watchreader.ReadingDays
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.BookFileCoordinator
import com.dsh.watchreader.data.BookImport
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.engine.ReadingEngine
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CancellationException

internal class CatalogRepository(
    private val app: Context,
    private val files: BookFiles,
    private val reading: ReadingStateStore,
) : BookCatalog, BookSearchStore, TransferBookStore {
    private val wordCounts = app.getSharedPreferences("wordcount", Context.MODE_PRIVATE)

    override fun bookExists(name: String) = files.find(name) != null
    override fun bookSize(name: String) = files.find(name)?.let(BookFileCoordinator::size) ?: 0L

    override fun cachedWordCount(name: String): Long? {
        val file = files.find(name) ?: return null
        val stored = wordCounts.getString(name, null) ?: return null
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
        } catch (_: Exception) {
            return null
        }
        cacheWordCount(name, count)
        return count
    }

    override fun cacheWordCount(name: String, count: Long) {
        val file = files.find(name) ?: return
        wordCounts.edit()
            .putString(name, "${file.length()}|${file.lastModified()}|$count")
            .apply()
    }

    override fun epubTitle(name: String): String? {
        val book = openBook(name)
        return try {
            book.title().trim { it <= ' ' }.takeIf { it.isNotEmpty() }
        } finally {
            book.close()
        }
    }

    override fun books() = files.list().map { file ->
        val name = file.name
        ShelfBook(name, Prefs.pinned(app, name), reading.progress(name), reading.bookSeconds(name))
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

    override fun setPinned(name: String, pinned: Boolean) = Prefs.setPinned(app, name, pinned)

    override fun deleteBook(name: String): Boolean {
        val file = files.find(name) ?: return false
        if (!BookFileCoordinator.delete(file)) return false
        wordCounts.edit().remove(name).apply()
        onBookDeleted(name)
        return true
    }

    override fun onBookDeleted(name: String) {
        Bookmarks.clear(app, name)
        reading.clearResume(name)
    }

    override fun booksDirectory() = files.directory()

    override fun transferPage(): String? = try {
        app.assets.open("transfer.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (_: IOException) {
        null
    }

}

internal class ReadingProgressRepository(private val app: Context, private val files: BookFiles) : ReadingStateStore {
    override fun resumeBook(): String? = Prefs.lastBook(app)?.takeIf { Prefs.readingActive(app) && files.find(it) != null }
    override fun onboardingDone() = Prefs.onboardingDone(app)
    override fun finishOnboarding() = Prefs.finishOnboarding(app)

    override fun startReading(name: String) = Prefs.startReading(app, name)
    override fun stopReading() = Prefs.setReadingActive(app, false)
    override fun clearResume(name: String) = Prefs.clearResume(app, name)

    override fun progress(name: String) = ReadingProgress(
        Prefs.chapter(app, name), Prefs.offset(app, name), Prefs.percent(app, name),
        Prefs.lastChapterTitle(app, name).orEmpty(), Prefs.lastRead(app, name),
    )

    override fun saveProgress(name: String, chapter: Int, offset: Int, percent: Int, title: String?) =
        Prefs.setPos(app, name, chapter, offset, percent, title)

    override fun recordReading(name: String, seconds: Int, since: Long): Boolean =
        Prefs.addReading(app, name, seconds, since)
    override fun bookSeconds(name: String) = Prefs.bookSeconds(app, name)
}

internal class BookmarkRepository(private val app: Context) : BookmarkStore {
    override fun bookmarks(name: String): List<Bookmark> = Bookmarks.list(app, name)
    override fun hasBookmark(name: String, chapter: Int, offset: Int) = Bookmarks.hasNear(app, name, chapter, offset)
    override fun addBookmark(name: String, bookmark: Bookmark) = Bookmarks.add(app, name, bookmark)
    override fun removeBookmark(name: String, chapter: Int, offset: Int) = Bookmarks.remove(app, name, chapter, offset)

}

internal class ReadingStatsRepository(private val app: Context) : ReadingStatisticsStore {
    override fun totalSeconds() = Prefs.totalSeconds(app)
    override fun weekSecondsByDay() = Prefs.weekSecondsByDay(app).toList()
    override fun todayIndex() = ReadingDays.todayIndex()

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

internal class ShelfPreferencesRepository(private val shelf: ShelfPreferences) : ShelfPreferencesStore {
    override var shelfQuery: String
        get() = shelf.query
        set(value) { shelf.query = value }
    override var shelfOrder: List<String>
        get() = shelf.order
        set(value) { shelf.order = value }

}
