package com.dsh.watchreader.repository

import com.dsh.watchreader.Book

import android.content.Context
import android.net.Uri
import com.dsh.watchreader.data.preferences.ShelfDataStore
import com.dsh.watchreader.data.preferences.ShelfMetadataStore
import com.dsh.watchreader.data.preferences.WordCountDataStore
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.reading.BookSearch
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * 书库数据访问：目录扫描、书籍元数据、字数缓存、搜索和删除入口。
 *
 * 所有带文件 I/O 的 suspend 方法都在 [Dispatchers.IO] 执行，并统一经过
 * [withOneShotBook] 取得/释放 [com.dsh.watchreader.reading.BookLease]。同步
 * 接口只保留兼容，页面和 ViewModel 必须使用 `*Suspend` 版本。
 */
internal class CatalogRepository(
    private val app: Context,
    private val files: BookFileAccess,
    private val reading: ReadingStateStore,
    private val shelfData: ShelfDataStore,
    private val metadata: ShelfMetadataStore,
    private val wordCounts: WordCountDataStore,
    private val bookmarks: BookmarkStore,
    private val deletion: BookDeletionService,
    private val txtChapterLimit: () -> Int,
) : BookCatalog, BookSearchStore, TransferBookStore {
    override fun bookExists(name: String) = files.bookFile(name) != null
    override fun bookSize(name: String) = files.bookFile(name)?.let(files::size) ?: 0L

    override fun cachedWordCount(name: String): Long? {
        val file = files.bookFile(name) ?: return null
        return WordCountRecord.parse(wordCounts.read(name))?.completed(file)
    }

    override suspend fun countWordsSuspend(name: String): Long? = try {
        withOneShotBookInterruptible(openBook(name)) { book -> countWordsFor(book, name) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLog.d("BookFiles", "word count failed ${AppLog.errorClass(error)}")
        null
    }

    /** 同步兼容入口；只能在已确认不在主线程的旧调用方使用。 */
    override fun countWords(name: String): Long? = try {
        // 一次性打开版权：读取与关闭都经过 BookLease.use，close 会等字数统计退出锁。
        withOneShotBookBlocking(openBook(name)) { book -> countWordsFor(book, name) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLog.d("BookFiles", "word count failed ${AppLog.errorClass(error)}")
        null
    }

    private fun countWordsFor(book: Book, name: String): Long =
        if (book is EpubBook) {
            countEpubWords(book)
        } else {
            book.charCount().also { cacheWordCount(name, it) }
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

    override suspend fun epubTitleSuspend(name: String): String? =
        withOneShotBookInterruptible(openBook(name)) { book ->
            book.title().trim().takeIf { it.isNotEmpty() }
        }

    /** 同步兼容入口；只能在已确认不在主线程的旧调用方使用。 */
    override fun epubTitle(name: String): String? =
        withOneShotBookBlocking(openBook(name)) { book ->
            book.title().trim().takeIf { it.isNotEmpty() }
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

    override suspend fun searchBookSuspend(name: String, query: String): List<BookSearch.Result> =
        withOneShotBookInterruptible(openBook(name)) { book ->
            BookSearch.search(book, query) { Thread.currentThread().isInterrupted }
        }

    /** 同步兼容入口；只能在已确认不在主线程的旧调用方使用。 */
    override fun searchBook(name: String, query: String): List<BookSearch.Result> =
        withOneShotBookBlocking(openBook(name)) { book ->
            BookSearch.search(book, query) { Thread.currentThread().isInterrupted }
        }

    override fun setPinned(name: String, pinned: Boolean) = shelfData.setPinned(name, pinned)

    override fun updatePinned(names: Collection<String>, pinned: Boolean): Boolean =
        shelfData.updatePinned(names, pinned)

    override fun deleteBook(name: String): Boolean = deletion.delete(name)

    override fun onBookDeleted(name: String) {
        deletion.cleanupAfterFileRemoved(name)
    }

    override fun booksDirectory() = files.bookDirectory()

    override fun transferPage(): String? = try {
        app.assets.open("transfer.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (error: IOException) {
        AppLog.d("BookFiles", "transfer page unavailable ${AppLog.errorClass(error)}")
        null
    }
}

private val EMPTY_READING_PROGRESS = ReadingProgress(0, 0, 0, "", 0L)

private fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000L

/** 每算完这么多章把断点写一次；中断最多丢这个数量的进度。 */
private const val WORD_COUNT_SAVE_CHAPTERS = 8
