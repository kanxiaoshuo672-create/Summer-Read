package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import android.graphics.Bitmap
import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.reading.ReaderSessionCoordinator
import com.dsh.watchreader.reading.ReadingSessionClock
import com.dsh.watchreader.reading.ReadingSessionRegistry
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReaderSettings
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.repository.ReadingSessionFactory
import com.dsh.watchreader.repository.ReadingSettings
import com.dsh.watchreader.repository.ReadingStateStore
import com.dsh.watchreader.repository.ShelfCollectionsSnapshot
import com.dsh.watchreader.repository.ShelfPreferencesStore
import com.dsh.watchreader.viewmodel.ReaderHostViewModel.OpenState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 书籍切换顺序测试：新书必须等旧书的 BookLease 关闭完成后再打开，
 * ViewModel 清理后旧书仍然会关闭。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderHostViewModelTest {
    private val events = Collections.synchronizedList(mutableListOf<String>())
    private lateinit var stores: ReaderStores
    private lateinit var catalog: FakeCatalog
    private lateinit var shelf: FakeShelf
    private lateinit var collections: FakeCollections
    private lateinit var host: ReaderHostViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        ReadingSessionRegistry.resetForTest()
        events.clear()
        stores = ReaderStores.withAccess(PreferenceFiles.of(FakeSharedPreferences()))
        catalog = FakeCatalog()
        shelf = FakeShelf()
        collections = FakeCollections()
        val sessions = ReadingSessionFactory { name ->
            ReaderSessionCoordinator(
                name,
                stores.statistics,
                stores.sessions,
                ReadingSessionClock({ 1_000L }, { 1_000L }),
            )
        }
        host = ReaderHostViewModel(
            catalog, shelf, collections, FakeReading(), FakeBookmarks(), FakeSettings(), sessions,
        )
    }

    @After
    fun tearDown() {
        runBlocking {
            host.closeBook()?.join()
        }
        ReadingSessionRegistry.resetForTest()
        Dispatchers.resetMain()
    }

    @Test
    fun switchingBooksWaitsForPreviousBookClose() = runBlocking {
        host.openBook("a.txt", -1, 0)
        awaitReady("a.txt")
        assertEquals(listOf("open:a.txt"), events)

        host.closeBook()
        host.openBook("b.txt", -1, 0)
        awaitReady("b.txt")

        val closeIndex = events.indexOf("close:a.txt")
        val openIndex = events.indexOf("open:b.txt")
        assertTrue("old close must be recorded", closeIndex >= 0)
        assertTrue("old book must close before the new one opens: $events", closeIndex < openIndex)
    }

    @Test
    fun nextUnreadVolumeArrivesAsIndependentState() = runBlocking {
        catalog.shelf = listOf(shelfBook("a.txt", 100), shelfBook("b.txt", 0), shelfBook("c.txt", 0))
        collections.list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt", "c.txt")))
        host.openBook("a.txt", -1, 0)
        awaitReady("a.txt")
        val next = awaitNext("b.txt")
        assertEquals("b", next.title)
    }

    @Test
    fun currentBookBecomesReadyWithoutWaitingForNextLookup() = runBlocking {
        catalog.shelf = listOf(shelfBook("a.txt", 100), shelfBook("b.txt", 0))
        collections.list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt")))
        catalog.blockBooks = CountDownLatch(1)
        try {
            host.openBook("a.txt", -1, 0)
            awaitReady("a.txt")
            assertTrue("next lookup should have started", catalog.booksEntered.await(5, TimeUnit.SECONDS))
            assertTrue(host.openState.value is OpenState.Ready)
            assertNull("next must not be ready yet", host.nextState.value.book)
            assertFalse("next must still be unresolved", host.nextState.value.resolved)
        } finally {
            catalog.blockBooks?.countDown()
        }
        assertEquals("b.txt", awaitNext("b.txt").name)
    }

    @Test
    fun nextStateUpdateKeepsReadyAndReaderInstanceUnchanged() = runBlocking {
        catalog.shelf = listOf(shelfBook("a.txt", 100), shelfBook("b.txt", 0))
        collections.list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt")))
        host.openBook("a.txt", -1, 0)
        val ready = awaitReady("a.txt")
        val reader = ready.reader

        awaitNext("b.txt")

        val current = host.openState.value
        assertSame("next lookup must not republish Ready", ready, current)
        assertSame(reader, (current as OpenState.Ready).reader)
    }

    @Test
    fun nextVolumeUsesTheVisibleShelfOrder() = runBlocking {
        catalog.shelf = listOf(
            shelfBook("a.txt", 0),
            shelfBook("b.txt", 0),
            shelfBook("c.txt", 0),
        )
        // 目录扫描是 a,b,c，但用户看到的书架顺序是 b,a,c。
        shelf.shelfOrder = listOf("b.txt", "a.txt", "c.txt")
        collections.list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt", "c.txt")))
        host.openBook("b.txt", -1, 0)
        awaitReady("b.txt")
        assertEquals("a.txt", awaitNext("a.txt").name)
    }

    @Test
    fun nextVolumeRespectsPinnedOrderInDisplayedCollection() = runBlocking {
        catalog.shelf = listOf(
            shelfBook("a.txt", 0),
            shelfBook("b.txt", 0),
            shelfBook("c.txt", 0, pinned = true),
        )
        shelf.shelfOrder = listOf("a.txt", "b.txt", "c.txt")
        collections.list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt", "c.txt")))
        host.openBook("c.txt", -1, 0)
        awaitReady("c.txt")
        // 书架把置顶的 c 排在最前，ui 顺序为 c,a,b；从 c 续读应到 a，而不是没有下一本。
        assertEquals("a.txt", awaitNext("a.txt").name)
    }

    @Test
    fun nextLookupFailureDoesNotAffectCurrentBook() = runBlocking {
        catalog.failBooks = true
        host.openBook("a.txt", -1, 0)
        awaitReady("a.txt")
        delay(150)
        assertTrue(host.openState.value is OpenState.Ready)
        assertNull(host.nextState.value.book)
        assertTrue("a failed lookup must resolve, not keep waiting", host.nextState.value.resolved)
    }

    @Test
    fun nextLookupReadsCollectionsInOneSnapshot() = runBlocking {
        catalog.shelf = listOf(shelfBook("a.txt", 100), shelfBook("b.txt", 0))
        collections.list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt")))
        host.openBook("a.txt", -1, 0)
        awaitReady("a.txt")
        awaitNext("b.txt")
        assertEquals(1, collections.snapshotCalls)
        assertEquals(0, collections.collectionsCalls)
    }

    @Test
    fun lateNextResultFromPreviousBookCannotOverwriteNewBook() = runBlocking {
        catalog.shelf = listOf(shelfBook("a.txt", 100), shelfBook("b.txt", 0), shelfBook("c.txt", 0))
        collections.list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt", "c.txt")))
        val slowLookup = CountDownLatch(1)
        catalog.blockBooks = slowLookup
        host.openBook("a.txt", -1, 0)
        awaitReady("a.txt")
        assertTrue(catalog.booksEntered.await(5, TimeUnit.SECONDS))

        // 让 B 的查询立即返回，然后释放 A 被卡住的旧查询。
        catalog.blockBooks = null
        host.openBook("b.txt", -1, 0)
        awaitReady("b.txt")
        assertEquals("c.txt", awaitNext("c.txt").name)
        slowLookup.countDown()
        delay(200)
        assertEquals("c.txt", host.nextState.value.book?.name)
    }

    @Test
    fun closeBookClosesOpenedBookOnce() = runBlocking {
        host.openBook("a.txt", -1, 0)
        val book = awaitReady("a.txt").book
        assertTrue(book is FakeBook)
        host.closeBook()?.join()
        assertEquals(1, (book as FakeBook).closeCount.get())
        assertEquals(1, events.count { it == "close:a.txt" })
        assertEquals(OpenState.Idle, host.openState.value)
    }

    private suspend fun awaitReady(name: String): ReaderHostViewModel.OpenState.Ready =
        withTimeout(5_000) {
            while (true) {
                val state = host.openState.value
                if (state is ReaderHostViewModel.OpenState.Ready && state.request.name == name) return@withTimeout state
                if (state is ReaderHostViewModel.OpenState.Failed) throw AssertionError(state.message)
                delay(5)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    private suspend fun awaitNext(name: String): NextBook =
        withTimeout(5_000) {
            while (true) {
                val next = host.nextState.value.book
                if (next?.name == name) return@withTimeout next
                delay(5)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    private inner class FakeBook(private val name: String) : Book {
        val closeCount = java.util.concurrent.atomic.AtomicInteger()
        override fun title() = name
        override fun author() = ""
        override fun format() = "TXT"
        override fun file() = File(name)
        override fun chapterCount() = 1
        override fun chapterTitle(index: Int) = "第一章"
        override fun chapter(index: Int) = Chapter()
        override fun image(path: String?, targetWidth: Int): Bitmap? = null
        override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int) = 0
        override fun charCount() = 0L
        override fun close() {
            closeCount.incrementAndGet()
            events.add("close:$name")
        }
    }

    private fun shelfBook(name: String, percent: Int, pinned: Boolean = false) = ShelfBook(
        name = name,
        pinned = pinned,
        progress = ReadingProgress(0, 0, percent, "", 0L),
        seconds = 0,
    )

    private class FakeShelf : ShelfPreferencesStore {
        override var shelfQuery: String = ""
        override var shelfOrder: List<String> = emptyList()
    }

    private inner class FakeCatalog : BookCatalog {
        var shelf: List<ShelfBook> = emptyList()
        var failBooks = false
        @Volatile
        var blockBooks: CountDownLatch? = null
        val booksEntered = CountDownLatch(1)
        val booksClosed = Collections.synchronizedMap(mutableMapOf<String, Boolean>())
        override fun bookExists(name: String) = true
        override fun bookSize(name: String) = 0L
        override fun epubTitle(name: String): String? = null
        override fun books(): List<ShelfBook> {
            if (failBooks) throw IllegalStateException("collection unavailable")
            val gate = blockBooks
            if (gate != null) {
                booksEntered.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            return shelf
        }
        override fun setPinned(name: String, pinned: Boolean) = Unit
        override fun deleteBook(name: String) = false
        override fun openBook(name: String): Book {
            events.add("open:$name")
            booksClosed[name] = false
            return FakeBook(name)
        }
        override fun cachedWordCount(name: String): Long? = null
        override fun countWords(name: String): Long? = null
        override fun cacheWordCount(name: String, count: Long) = Unit
        override fun bookSeconds(name: String) = 0
    }

    private class FakeCollections : ReadingCollectionSource {
        var list: List<ReadingCollection> = emptyList()
        var ignored: Set<String> = emptySet()
        var snapshotCalls = 0
        var collectionsCalls = 0
        override fun collections(): List<ReadingCollection> {
            collectionsCalls++
            return list
        }
        override fun collectionOf(book: String): ReadingCollection? =
            list.firstOrNull { book in it.books }
        override fun assign(book: String, collection: String?): Boolean = true
        override fun autoIgnored(): Set<String> = ignored
        override fun setAutoIgnored(book: String, ignored: Boolean) = Unit
        override fun snapshot(): ShelfCollectionsSnapshot {
            snapshotCalls++
            return ShelfCollectionsSnapshot(list, ignored)
        }
    }

    private class FakeReading : ReadingStateStore {
        override fun resumeBook(): String? = null
        override fun clearResume(name: String) = Unit
        override fun progress(name: String) = ReadingProgress(0, 0, 0, "", 0L)
        override fun saveProgress(name: String, chapter: Int, offset: Int, percent: Int, title: String?, durable: Boolean) = true
        override fun bookSeconds(name: String) = 0
    }

    private class FakeBookmarks : BookmarkStore {
        override fun bookmarks(name: String): List<Bookmark> = emptyList()
        override fun hasBookmark(name: String, chapter: Int, offset: Int) = false
        override fun addBookmark(name: String, bookmark: Bookmark) = true
        override fun removeBookmark(name: String, chapter: Int, offset: Int) = Unit
        override fun clearBookmarks(name: String) = Unit
    }

    private class FakeSettings : ReaderSettings {
        override val current = ReadingSettings(18, 130, 0, 0, 0, false, false, -1, true, true, 50, 80, 50, false, 100)
        override fun setAutoSpeed(value: Int) = Unit
        override fun onboardingDone() = true
        override fun finishOnboarding() = Unit
    }
}
