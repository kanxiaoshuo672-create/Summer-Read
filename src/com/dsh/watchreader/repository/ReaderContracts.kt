package com.dsh.watchreader.repository

import android.net.Uri
import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.data.preferences.DayBookReading
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.reading.ReaderSessionCoordinator

/** 一次书架读取的批量结果；字数缓存和耗时只用于书架，不改变单本接口语义。 */
internal data class ShelfReadSnapshot(
    val books: List<ShelfBook>,
    val wordCounts: Map<String, Long>,
    val directoryMs: Long = 0L,
    val metadataMs: Long = 0L,
    val wordCountMs: Long = 0L,
)

internal interface BookCatalog {
    fun bookExists(name: String): Boolean
    fun bookSize(name: String): Long

    /** 同步兼容入口；可能执行文件 I/O，禁止在主线程调用。 */
    fun epubTitle(name: String): String?

    /** 协程入口：读取 EPUB 标题并在 IO 调度器执行，页面应优先使用本方法。 */
    suspend fun epubTitleSuspend(name: String): String? = epubTitle(name)
    fun books(): List<ShelfBook>
    fun setPinned(name: String, pinned: Boolean)

    /**
     * 批量修改指定书籍的置顶状态，其他置顶书籍保持不变。
     *
     * 默认实现只为测试替身保留：生产实现必须在一次事务中合并当前置顶集合，
     * 返回真实持久化结果。默认实现无法得知 [setPinned] 是否真正落盘，因此
     * 只用于单本书/替身场景。
     */
    fun updatePinned(names: Collection<String>, pinned: Boolean): Boolean {
        var confirmed = true
        for (name in names) {
            try {
                setPinned(name, pinned)
            } catch (_: Exception) {
                confirmed = false
            }
        }
        return confirmed
    }

    fun deleteBook(name: String): Boolean
    fun openBook(name: String): Book

    /**
     * 一次扫描目录并批量读取置顶/进度/时长/字数缓存。
     *
     * 默认实现只为测试替身保留兼容；生产实现必须避免逐本重新查找文件。
     */
    fun shelfSnapshot(): ShelfReadSnapshot {
        val all = books()
        return ShelfReadSnapshot(
            books = all,
            wordCounts = all.mapNotNull { book -> cachedWordCount(book.name)?.let { book.name to it } }.toMap(),
        )
    }

    /** 已缓存的字数；文件大小或修改时间变化后视为失效。 */
    fun cachedWordCount(name: String): Long?

    /** 同步兼容入口；可能执行文件 I/O，禁止在主线程调用。 */
    fun countWords(name: String): Long?

    /** 协程入口：统计字数并在 IO 调度器执行，页面应优先使用本方法。 */
    suspend fun countWordsSuspend(name: String): Long? = countWords(name)

    /** 用已打开书籍算出的字数写入缓存。 */
    fun cacheWordCount(name: String, count: Long)

    /** 单本书已累计的阅读时长（秒），用于书详情展示。 */
    fun bookSeconds(name: String): Int
}

internal data class ShelfCollectionsSnapshot(
    val collections: List<ReadingCollection>,
    val autoIgnored: Set<String>,
)

/** 手动合集 + 自动合并豁免；只做元数据读写，不碰书籍文件。 */
internal interface ReadingCollectionSource {
    fun collections(): List<ReadingCollection>
    fun collectionOf(book: String): ReadingCollection?
    fun assign(book: String, collection: String?): Boolean

    /**
     * 批量移出合集：生产实现必须一次读取、一次编码、一次提交。
     * 默认实现只用于测试替身，逐本调用旧接口。
     */
    fun removeFromCollections(books: Collection<String>): Boolean {
        var confirmed = true
        for (book in books) {
            if (!assign(book, null)) confirmed = false
        }
        return confirmed
    }

    fun autoIgnored(): Set<String>
    fun setAutoIgnored(book: String, ignored: Boolean)

    /**
     * 批量设置自动合并豁免；生产实现必须一次读取、一次提交。
     * 默认实现只用于测试替身，逐本调用旧接口。
     */
    fun setAutoIgnored(books: Collection<String>, ignored: Boolean): Boolean {
        for (book in books) setAutoIgnored(book, ignored)
        return true
    }

    /** 合集和自动合并豁免在同一个 JSON/文件中，生产实现应一次读出。 */
    fun snapshot(): ShelfCollectionsSnapshot = ShelfCollectionsSnapshot(collections(), autoIgnored())
}

internal interface ShelfPreferencesStore {
    var shelfQuery: String
    var shelfOrder: List<String>
}

/** 阅读页只读设置 + 自动滚屏速度；测试可替换，不依赖 Android Context。 */
internal interface ReaderSettings {
    val current: ReadingSettings
    fun setAutoSpeed(value: Int)
    fun onboardingDone(): Boolean
    fun finishOnboarding()
}

internal interface ReadingStateStore {
    fun resumeBook(): String?

    /**
     * 最近打开/阅读过的书名，不要求阅读会话仍处于活跃状态。
     * 默认回落续读书名，兼容只实现续读的测试替身。
     */
    fun recentBook(): String? = resumeBook()

    fun clearResume(name: String)

    /** 书籍删除后清理位置键；默认实现只清续读标记，测试替身可保持兼容。 */
    fun clearProgress(name: String) {
        clearResume(name)
    }
    fun progress(name: String): ReadingProgress
    fun saveProgress(name: String, chapter: Int, offset: Int, percent: Int, title: String?, durable: Boolean = true): Boolean
    fun bookSeconds(name: String): Int
}

internal interface BookmarkStore {
    fun bookmarks(name: String): List<Bookmark>
    fun hasBookmark(name: String, chapter: Int, offset: Int): Boolean
    fun addBookmark(name: String, bookmark: Bookmark): Boolean
    fun removeBookmark(name: String, chapter: Int, offset: Int)
    fun clearBookmarks(name: String)
}

internal interface ReadingStatisticsSource {
    fun totalSeconds(): Int
    fun weekSecondsByDay(): List<Int>

    /** 按周偏移读取 7 天；默认回落本周，避免破坏无关测试替身。 */
    fun weekSecondsByDay(weekOffset: Int): List<Int> = weekSecondsByDay()
    fun todayIndex(): Int

    /** 全部每日 × 单书明细（永久保留），供阅读记录详情页使用。 */
    fun dayBookStats(): List<DayBookReading>

    /** 当前书名对应的稳定身份；旧测试替身或未迁移数据可能返回 null。 */
    fun bookIdFor(book: String): String? = null
}

internal interface BookImportStore {
    interface ImportBatch {
        fun cancel(): Int
        suspend fun run(
            tree: Uri?,
            uris: List<Uri>,
            progress: suspend (Int, Int, String) -> Unit,
            keepBoth: suspend (String) -> Boolean,
        ): ImportResult
    }

    fun newImport(): ImportBatch
}

internal data class ImportResult(val saved: Int, val total: Int, val oversize: Int)

internal interface TransferBookStore {
    fun booksDirectory(): java.io.File
    fun transferPage(): String?

    /** 局域网删除必须走与书架相同的统一删除入口。 */
    fun deleteBook(name: String): Boolean

    /** 兼容旧调用：调用方已删除文件，只继续完成元数据清理。 */
    fun onBookDeleted(name: String)
}

internal interface BookSearchStore {
    /** 同步兼容入口；可能执行文件 I/O，禁止在主线程调用。 */
    fun searchBook(name: String, query: String): List<BookSearch.Result>

    /** 协程入口：允许取消并在 IO 调度器执行，页面应优先使用本方法。 */
    suspend fun searchBookSuspend(name: String, query: String): List<BookSearch.Result> =
        searchBook(name, query)
}

/** 每打开一本书创建一个独立会话协调器；由 Repository 提供存储依赖。 */
internal fun interface ReadingSessionFactory {
    fun create(book: String): ReaderSessionCoordinator
}
