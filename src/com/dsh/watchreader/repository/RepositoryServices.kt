package com.dsh.watchreader.repository

import com.dsh.watchreader.Book
import com.dsh.watchreader.data.ShelfPreferences
import android.content.Context
import android.net.Uri
import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.reading.txt.TxtArtifactStore
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.ReadingDays
import com.dsh.watchreader.data.BookImport
import com.dsh.watchreader.data.preferences.BookmarkDataStore
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingCollectionsStore
import com.dsh.watchreader.data.preferences.ReadingProgressStore
import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore
import com.dsh.watchreader.data.preferences.ShelfDataStore
import com.dsh.watchreader.data.preferences.ShelfMetadataStore
import com.dsh.watchreader.data.preferences.WordCountDataStore
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.reading.BookLease
import com.dsh.watchreader.epub.EpubBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal class CatalogRepository(
    private val app: Context,
    private val files: BookFileAccess,
    private val reading: ReadingStateStore,
    private val shelfData: ShelfDataStore,
    private val metadata: ShelfMetadataStore,
    private val wordCounts: WordCountDataStore,
    private val bookmarks: BookmarkStore,
    private val deletionCleanup: BookDeletionCleanup,
    private val txtChapterLimit: () -> Int,
) : BookCatalog, BookSearchStore, TransferBookStore {
    override fun bookExists(name: String) = files.bookFile(name) != null
    override fun bookSize(name: String) = files.bookFile(name)?.let(files::size) ?: 0L

    override fun cachedWordCount(name: String): Long? {
        val file = files.bookFile(name) ?: return null
        return WordCountRecord.parse(wordCounts.read(name))?.completed(file)
    }

    override fun countWords(name: String): Long? = try {
        // 一次性打开版权：读取与关闭都经过 BookLease.use，close 会等字数统计退出锁。
        withOneShotBook(openBook(name)) { book ->
            if (book is EpubBook) {
                countEpubWords(book)
            } else {
                book.charCount().also { cacheWordCount(name, it) }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLog.d("BookFiles", "word count failed ${AppLog.errorClass(error)}")
        null
    }

    /**
     * EPUB 按章续算：已算完的前缀与累计字数落在 wordcount 里，超时/中断后下次
     * 从断点继续，不必整本重新解压。完成时写 done = -1。
     */
    private fun countEpubWords(book: EpubBook): Long {
        val file = book.file()
        val record = WordCountRecord.parse(wordCounts.read(file.name))?.takeIf { it.matches(file) }
        if (record != null && record.done < 0) return record.total
        var start = record?.done ?: 0
        var startCount = record?.total ?: 0L
        if (start > book.chapterCount()) {
            start = 0
            startCount = 0L
        }
        val count = book.charCountResumable(start, startCount) { done, total ->
            if (done % WORD_COUNT_SAVE_CHAPTERS == 0) {
                wordCounts.write(file.name, WordCountRecord.of(file, total, done).serialize())
            }
        }
        wordCounts.write(file.name, WordCountRecord.of(file, count, -1).serialize())
        return count
    }

    override fun cacheWordCount(name: String, count: Long) {
        val file = files.bookFile(name) ?: return
        wordCounts.write(name, "${file.length()}|${file.lastModified()}|$count")
    }

    override fun epubTitle(name: String): String? =
        withOneShotBook(openBook(name)) { book ->
            book.title().trim { it <= ' ' }.takeIf { it.isNotEmpty() }
        }

    override fun bookSeconds(name: String): Int = reading.bookSeconds(name)

    override fun books(): List<ShelfBook> = readShelf(includeWordCounts = false).books

    override fun shelfSnapshot(): ShelfReadSnapshot = readShelf(includeWordCounts = true)

    /**
     * 书架一次性读取：目录只扫描一次，置顶/进度/时长在一次读锁内批量取，
     * 字数缓存也只取一次。逐本 `File.isFile` + 三套 Store 加锁会产生 O(书籍数)
     * 的重复系统调用，尤其影响 500～1000 本时的重新进入。
     */
    private fun readShelf(includeWordCounts: Boolean): ShelfReadSnapshot {
        val directoryStarted = System.nanoTime()
        val bookFiles = files.bookFiles()
        val directoryMs = elapsedMs(directoryStarted)
        val names = ArrayList<String>(bookFiles.size)
        for (file in bookFiles) names.add(file.name)

        val metadataStarted = System.nanoTime()
        val metadataSnapshot = metadata.read(names)
        val books = ArrayList<ShelfBook>(bookFiles.size)
        for (file in bookFiles) {
            val name = file.name
            val storedProgress = metadataSnapshot.progress[name]
            books.add(
                ShelfBook(
                    name = name,
                    pinned = name in metadataSnapshot.pinned,
                    progress = if (storedProgress == null) {
                        EMPTY_READING_PROGRESS
                    } else {
                        ReadingProgress(
                            storedProgress.chapter,
                            storedProgress.offset,
                            storedProgress.percent,
                            storedProgress.title,
                            storedProgress.lastRead,
                        )
                    },
                    seconds = metadataSnapshot.seconds[name] ?: 0,
                ),
            )
        }
        val metadataMs = elapsedMs(metadataStarted)

        val wordStarted = System.nanoTime()
        val rawCounts = if (includeWordCounts) wordCounts.readAll(names) else emptyMap()
        val counts = if (includeWordCounts) HashMap<String, Long>(rawCounts.size) else HashMap()
        if (includeWordCounts) {
            for (file in bookFiles) {
                val raw = rawCounts[file.name] ?: continue
                WordCountRecord.parse(raw)?.completed(file)?.let { counts[file.name] = it }
            }
        }
        return ShelfReadSnapshot(
            books = books,
            wordCounts = counts,
            directoryMs = directoryMs,
            metadataMs = metadataMs,
            wordCountMs = elapsedMs(wordStarted),
        )
    }

    override fun openBook(name: String) =
        ReadingEngine.open(files.bookFile(name) ?: throw FileNotFoundException(name), txtChapterLimit)

    override fun searchBook(name: String, query: String): List<BookSearch.Result> =
        withOneShotBook(openBook(name)) { book ->
            BookSearch.search(book, query) { Thread.currentThread().isInterrupted }
        }

    override fun setPinned(name: String, pinned: Boolean) = shelfData.setPinned(name, pinned)

    override fun updatePinned(names: Collection<String>, pinned: Boolean): Boolean =
        shelfData.updatePinned(names, pinned)

    override fun deleteBook(name: String): Boolean {
        val file = files.bookFile(name) ?: return false
        // 文件删除失败时保留所有元数据；只有确认文件不存在后才清理进度/书签/合集。
        if (!files.delete(file)) return false
        TxtArtifactStore.discard(file)
        onBookDeleted(name)
        return true
    }

    override fun onBookDeleted(name: String) {
        reading.clearResume(name)
        deletionCleanup.cleanup(name)
    }

    override fun booksDirectory() = files.bookDirectory()

    override fun transferPage(): String? = try {
        app.assets.open("transfer.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (error: IOException) {
        AppLog.d("BookFiles", "transfer page unavailable ${AppLog.errorClass(error)}")
        null
    }
}

internal class ReadingProgressRepository(
    private val files: BookFileAccess,
    private val progress: ReadingProgressStore,
    private val sessions: ReadingSessionStore,
    private val statistics: ReadingStatisticsStore,
) : ReadingStateStore {
    override fun resumeBook(): String? =
        sessions.resumeBook()?.takeIf { files.bookFile(it) != null }

    override fun recentBook(): String? =
        sessions.lastBook()?.takeIf { files.bookFile(it) != null }

    override fun clearResume(name: String) {
        sessions.clearResume(name)
    }

    override fun clearProgress(name: String) {
        progress.clear(name)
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
    override fun removeFromCollections(books: Collection<String>): Boolean = store.removeFromCollections(books)
    override fun autoIgnored(): Set<String> = store.autoIgnored()
    override fun setAutoIgnored(book: String, ignored: Boolean) = store.setAutoIgnored(book, ignored)
    override fun setAutoIgnored(books: Collection<String>, ignored: Boolean): Boolean =
        store.setAutoIgnored(books, ignored)
    override fun snapshot(): ShelfCollectionsSnapshot = store.snapshot().let {
        ShelfCollectionsSnapshot(it.collections, it.autoIgnored)
    }
}

internal class ReadingStatsRepository(private val store: com.dsh.watchreader.data.preferences.ReadingStatisticsStore) : ReadingStatisticsSource {
    override fun totalSeconds() = store.totalSeconds()
    override fun weekSecondsByDay() = store.weekSecondsByDay()
    override fun weekSecondsByDay(weekOffset: Int) = store.weekSecondsByDay(weekOffset)
    override fun todayIndex() = ReadingDays.todayIndex()
    override fun dayBookStats() = store.dayBookStats()
    override fun bookIdFor(book: String): String? = store.bookIdFor(book)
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

private val EMPTY_READING_PROGRESS = ReadingProgress(0, 0, 0, "", 0L)

private fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000L

/**
 * wordcount 记录的两种格式：
 * - 旧版 `size|mtime|count`，一律视为已完成；
 * - 新版 `2|size|mtime|total|done`，done 是已算完的章节数，-1 表示完成。
 *
 * 文件大小或修改时间变化后整条记录作废，断点不会串到另一本书上。
 */
private class WordCountRecord(
    val size: Long,
    val modified: Long,
    val total: Long,
    val done: Int,
) {
    fun matches(file: File): Boolean = size == file.length() && modified == file.lastModified()

    fun completed(file: File): Long? = if (matches(file) && done < 0) total else null

    fun serialize(): String = "$VERSION|$size|$modified|$total|$done"

    companion object {
        const val VERSION = "2"

        fun of(file: File, total: Long, done: Int): WordCountRecord =
            WordCountRecord(file.length(), file.lastModified(), total, done)

        fun parse(raw: String?): WordCountRecord? {
            if (raw == null) return null
            val parts = raw.split('|')
            if (parts.size == 3) {
                val size = parts[0].toLongOrNull() ?: return null
                val modified = parts[1].toLongOrNull() ?: return null
                val count = parts[2].toLongOrNull() ?: return null
                return WordCountRecord(size, modified, count, -1)
            }
            if (parts.size != 5 || parts[0] != VERSION) return null
            val size = parts[1].toLongOrNull() ?: return null
            val modified = parts[2].toLongOrNull() ?: return null
            val total = parts[3].toLongOrNull() ?: return null
            val done = parts[4].toIntOrNull() ?: return null
            return WordCountRecord(size, modified, total, done)
        }
    }
}

/** 每算完这么多章把断点写一次；中断最多丢这个数量的进度。 */
private const val WORD_COUNT_SAVE_CHAPTERS = 8


/**
 * 一次性书籍读取：所有权交给 BookLease，读取结束（含取消/异常）后释放并等待
 * close 完成，调用方不能再自行 close。
 */
private fun <T> withOneShotBook(book: com.dsh.watchreader.Book, block: (com.dsh.watchreader.Book) -> T): T =
    runBlocking { BookLease(book).use { block(it) } }
