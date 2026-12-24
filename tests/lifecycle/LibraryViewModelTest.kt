package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import com.dsh.watchreader.Book
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ReadingStatisticsSource
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.repository.ShelfCollectionsSnapshot
import com.dsh.watchreader.repository.ShelfPreferencesStore
import com.dsh.watchreader.repository.ShelfReadSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 书架缓存优先：构造 ViewModel 时必须同步拿到缓存，后台刷新再替换；
 * 刷新失败不能清空已显示的数据。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun book(
        name: String,
        pinned: Boolean = false,
        percent: Int = 0,
        seconds: Int = 0,
    ) = ShelfBook(
        name = name,
        pinned = pinned,
        progress = ReadingProgress(0, 0, percent, "", 0),
        seconds = seconds,
    )

    private fun snapshot(vararg books: ShelfBook): LibrarySnapshot {
        val all = books.toList()
        return LibrarySnapshot(
            all = all,
            groups = all.map { BookGroup("b:${it.name}", it.name, listOf(it), auto = false, manual = false) },
            wordCounts = all.associate { it.name to 10L },
            totalSeconds = 100,
            collectionCount = 0,
            collections = emptyList(),
            autoIgnored = emptySet(),
            loadedAtMs = 1L,
        )
    }

    @Test
    fun cachedSnapshotIsVisibleBeforeAnyRepositoryRead() {
        val cache = LibrarySnapshotCache()
        cache.store(snapshot(book("a.txt")))
        val catalog = FakeCatalog(ShelfReadSnapshot(listOf(book("b.epub")), emptyMap()))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)

        assertFalse(vm.state.value.loading)
        assertEquals(listOf("b:a.txt"), vm.state.value.rows.map { it.key })
        assertEquals(10L, vm.state.value.wordCounts["a.txt"])
        assertTrue(vm.cacheHit)
        assertEquals(0, catalog.snapshotCalls)
    }

    @Test
    fun queryOnlyRebuildsFilteredRowsWithoutRepositoryRefresh() {
        val cache = LibrarySnapshotCache()
        cache.store(snapshot(book("alpha.txt"), book("beta.epub")))
        val catalog = FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap()))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)

        vm.applyQuery("beta")
        assertEquals(listOf("beta.epub"), vm.state.value.books.map { it.name })
        assertEquals(listOf("b:beta.epub"), vm.state.value.rows.map { it.key })
        assertEquals(0, catalog.snapshotCalls)
    }

    @Test
    fun backgroundRefreshPublishesFreshDataAndReplacesCache() = runBlocking {
        val first = book("a.txt")
        val cache = LibrarySnapshotCache()
        cache.store(snapshot(first))
        val fresh = listOf(book("b.epub"))
        val catalog = FakeCatalog(ShelfReadSnapshot(fresh, mapOf("b.epub" to 200L), metadataMs = 3))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)

        vm.refresh(force = true)
        await { vm.state.value.all.any { it.name == "b.epub" } }
        assertEquals(listOf("b.epub"), vm.state.value.all.map { it.name })
        assertEquals(200L, vm.state.value.wordCounts["b.epub"])
        assertEquals(1, catalog.snapshotCalls)
        assertEquals("b.epub", cache.take()?.all?.single()?.name)
    }

    @Test
    fun failedRefreshKeepsLastVisibleSnapshot() = runBlocking {
        val cached = book("a.txt")
        val cache = LibrarySnapshotCache()
        cache.store(snapshot(cached))
        val catalog = FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap())).apply { fail = true }
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)
        val before = vm.state.value

        vm.refresh(force = true)
        await { catalog.snapshotCalls > 0 }
        delay(100)
        assertEquals(before.all, vm.state.value.all)
        assertFalse(vm.state.value.loadFailed)
    }

    @Test
    fun pinUpdatesSortOrderAndCacheWithoutRepositoryRescan() {
        val cache = LibrarySnapshotCache()
        cache.store(snapshot(book("a.txt"), book("b.epub")))
        val catalog = FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap()))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)

        assertTrue(vm.togglePin(vm.state.value.all.first { it.name == "b.epub" }))
        assertEquals(listOf("b.epub", "a.txt"), vm.state.value.all.map { it.name })
        assertTrue(vm.state.value.all.first().pinned)
        assertEquals(0, catalog.snapshotCalls)
        assertEquals(1, catalog.batchPinCalls)
        assertEquals(listOf("b.epub"), catalog.lastPinNames)
        assertEquals("b.epub", cache.take()?.all?.first()?.name)
    }

    @Test
    fun groupPinUsesOneBatchUpdateForAllMembers() {
        val cache = LibrarySnapshotCache()
        cache.store(collectionSnapshot(manual = true, book("a.txt"), book("b.txt")))
        val catalog = FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap()))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)

        val group = vm.state.value.groups.single()
        assertTrue(vm.togglePin(group))

        assertEquals(1, catalog.batchPinCalls)
        assertEquals(listOf("a.txt", "b.txt"), catalog.lastPinNames)
        assertEquals(true, catalog.lastPinnedValue)
        assertTrue(vm.state.value.all.all { it.pinned })
        assertEquals(0, catalog.snapshotCalls)
    }

    @Test
    fun failedBatchPinReloadsTrueStateAndDoesNotCommitLocalSuccess() = runBlocking {
        val books = listOf(book("a.txt"), book("b.txt"))
        val cache = LibrarySnapshotCache()
        cache.store(collectionSnapshot(manual = true, *books.toTypedArray()))
        val catalog = FakeCatalog(ShelfReadSnapshot(books, emptyMap())).apply { batchPinResult = false }
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)

        assertFalse(vm.togglePin(vm.state.value.groups.single()))

        await { catalog.snapshotCalls > 0 }
        delay(50)
        assertTrue("local snapshot must not report pinned", vm.state.value.all.none { it.pinned })
    }

    @Test
    fun detachManualGroupUsesOneBatchRemove() {
        val names = listOf("a.txt", "b.txt")
        val cache = LibrarySnapshotCache()
        cache.store(collectionSnapshot(manual = true, book("a.txt"), book("b.txt")))
        val collections = FakeCollections().apply {
            list = listOf(ReadingCollection("系列", names))
        }
        val catalog = FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap()))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), collections, emptySet(), cache)

        assertTrue(vm.detach(vm.state.value.groups.single()))

        assertEquals(1, collections.removeCalls)
        assertEquals(0, collections.assignCalls)
        assertEquals(names, collections.lastBatch)
        assertEquals(0, catalog.snapshotCalls)
        assertTrue(vm.state.value.collections.isEmpty())
    }

    @Test
    fun detachAutoGroupUsesOneBatchAutoIgnore() {
        val cache = LibrarySnapshotCache()
        cache.store(collectionSnapshot(manual = false, book("x 1.txt"), book("x 2.txt")))
        val collections = FakeCollections()
        val vm = LibraryViewModel(
            FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap())),
            FakeShelf(), FakeStats(), collections, emptySet(), cache,
        )

        assertTrue(vm.detach(vm.state.value.groups.single()))

        assertEquals(1, collections.batchIgnoreCalls)
        assertEquals(0, collections.singleIgnoreCalls)
        assertEquals(setOf("x 1.txt", "x 2.txt"), vm.state.value.autoIgnored)
    }

    @Test
    fun failedDetachReloadsFromRepository() = runBlocking {
        val cache = LibrarySnapshotCache()
        cache.store(collectionSnapshot(manual = true, book("a.txt"), book("b.txt")))
        val collections = FakeCollections().apply {
            list = listOf(ReadingCollection("系列", listOf("a.txt", "b.txt")))
            batchResult = false
        }
        val catalog = FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap()))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), collections, emptySet(), cache)

        assertFalse(vm.detach(vm.state.value.groups.single()))

        await { catalog.snapshotCalls > 0 }
        delay(50)
        assertEquals("系列", vm.state.value.collections.single().name)
    }

    @Test
    fun deleteUpdatesRowsAndCacheWithoutFullRefresh() {
        val cache = LibrarySnapshotCache()
        cache.store(snapshot(book("a.txt"), book("b.epub")))
        val catalog = FakeCatalog(ShelfReadSnapshot(emptyList(), emptyMap()))
        val vm = LibraryViewModel(catalog, FakeShelf(), FakeStats(), FakeCollections(), emptySet(), cache)

        assertTrue(vm.delete("a.txt"))
        assertEquals(listOf("b.epub"), vm.state.value.all.map { it.name })
        assertEquals(0, catalog.snapshotCalls)
        assertEquals(listOf("b.epub"), cache.take()?.all?.map { it.name })
    }

    @Test
    fun recentOnTopSortsOnlyTheShelfDisplayOrder() = runBlocking {
        val books = listOf(book("a.txt"), book("b.epub"), book("c.txt"))
        val catalog = FakeCatalog(ShelfReadSnapshot(books, emptyMap()))
        val shelf = FakeShelf().apply { shelfOrder = listOf("c.txt", "a.txt", "b.epub") }
        val vm = LibraryViewModel(
            catalog, shelf, FakeStats(), FakeCollections(), emptySet(), null,
            recentOnTop = true, recentBook = "b.epub",
        )

        vm.refresh(force = true)
        await { !vm.state.value.loading }

        assertEquals(listOf("b.epub", "c.txt", "a.txt"), vm.state.value.all.map { it.name })
    }

    @Test
    fun sortSwitchAndModeChangesReorderOnRefreshWithoutRebuilding() = runBlocking {
        val books = listOf(
            book("a.txt", percent = 20, seconds = 100),
            book("b.epub", percent = 80, seconds = 50),
            book("c.txt", percent = 50, seconds = 200),
            book("d.epub", percent = 10, seconds = 300),
        )
        val catalog = FakeCatalog(ShelfReadSnapshot(books, emptyMap()))
        val shelf = FakeShelf().apply { shelfOrder = listOf("a.txt", "b.epub", "c.txt", "d.epub") }
        var enabled = false
        var mode = ShelfSortMode.RECENT
        var recent = "d.epub"
        val vm = LibraryViewModel(
            catalog, shelf, FakeStats(), FakeCollections(), emptySet(), null,
            sortEnabled = { enabled },
            sortMode = { mode },
            recentBookProvider = { recent },
        )

        vm.refresh(force = true)
        await { !vm.state.value.loading }
        assertEquals(listOf("a.txt", "b.epub", "c.txt", "d.epub"), vm.state.value.all.map { it.name })

        enabled = true
        mode = ShelfSortMode.PROGRESS
        vm.refresh()
        await { vm.state.value.all.map { it.name } == listOf("b.epub", "c.txt", "a.txt", "d.epub") }

        mode = ShelfSortMode.DURATION
        vm.refresh()
        await { vm.state.value.all.map { it.name } == listOf("d.epub", "c.txt", "a.txt", "b.epub") }

        mode = ShelfSortMode.RECENT
        recent = "a.txt"
        vm.refresh()
        await { vm.state.value.all.map { it.name } == listOf("a.txt", "b.epub", "c.txt", "d.epub") }

        enabled = false
        vm.refresh()
        await { vm.state.value.all.map { it.name } == listOf("a.txt", "b.epub", "c.txt", "d.epub") }
    }

    @Test
    fun sortModeChangeKeepsCollectionVolumeOrderInsideTheGroup() = runBlocking {
        val books = listOf(
            book("x 2.txt", percent = 90, seconds = 200),
            book("x 1.txt", percent = 10, seconds = 50),
            book("other.txt", percent = 50, seconds = 1_000),
        )
        val catalog = FakeCatalog(ShelfReadSnapshot(books, emptyMap()))
        val shelf = FakeShelf().apply { shelfOrder = listOf("other.txt", "x 2.txt", "x 1.txt") }
        var enabled = false
        val vm = LibraryViewModel(
            catalog, shelf, FakeStats(), FakeCollections(), emptySet(), null,
            sortEnabled = { enabled },
            sortMode = { ShelfSortMode.DURATION },
        )

        vm.refresh(force = true)
        await { !vm.state.value.loading }
        enabled = true
        vm.refresh()
        await { vm.state.value.all.first().name == "other.txt" }

        val group = vm.state.value.groups.single { it.books.size == 2 }
        assertEquals(listOf("x 1.txt", "x 2.txt"), group.books.map { it.name })
    }

    private fun collectionSnapshot(manual: Boolean, vararg books: ShelfBook): LibrarySnapshot {
        val all = books.toList()
        val key = if (manual) "c:系列" else "a:x"
        val group = BookGroup(key, "系列", all, auto = !manual, manual = manual)
        return LibrarySnapshot(
            all = all,
            groups = listOf(group),
            wordCounts = all.associate { it.name to 10L },
            totalSeconds = 100,
            collectionCount = if (manual) 1 else 0,
            collections = if (manual) listOf(ReadingCollection("系列", all.map { it.name })) else emptyList(),
            autoIgnored = emptySet(),
            loadedAtMs = 1L,
        )
    }

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(3_000) {
            while (!condition()) delay(5)
        }
    }

    private class FakeShelf : ShelfPreferencesStore {
        override var shelfQuery: String = ""
        override var shelfOrder: List<String> = emptyList()
    }

    private class FakeStats : ReadingStatisticsSource {
        override fun totalSeconds() = 100
        override fun weekSecondsByDay() = emptyList<Int>()
        override fun weekSecondsByDay(weekOffset: Int) = emptyList<Int>()
        override fun todayIndex() = 0
        override fun dayBookStats() = emptyList<com.dsh.watchreader.data.preferences.DayBookReading>()
    }

    private class FakeCollections : ReadingCollectionSource {
        var list: List<ReadingCollection> = emptyList()
        var ignored: Set<String> = emptySet()
        var assignCalls = 0
        var singleIgnoreCalls = 0
        var removeCalls = 0
        var batchIgnoreCalls = 0
        var batchResult = true
        var lastBatch: List<String> = emptyList()

        override fun collections(): List<ReadingCollection> = list
        override fun collectionOf(book: String): ReadingCollection? =
            list.firstOrNull { book in it.books }
        override fun assign(book: String, collection: String?): Boolean {
            assignCalls++
            return true
        }
        override fun removeFromCollections(books: Collection<String>): Boolean {
            removeCalls++
            lastBatch = books.toList()
            return batchResult
        }
        override fun autoIgnored(): Set<String> = ignored
        override fun setAutoIgnored(book: String, ignored: Boolean) {
            singleIgnoreCalls++
        }
        override fun setAutoIgnored(books: Collection<String>, ignored: Boolean): Boolean {
            batchIgnoreCalls++
            lastBatch = books.toList()
            return batchResult
        }
        override fun snapshot(): ShelfCollectionsSnapshot = ShelfCollectionsSnapshot(list, ignored)
    }

    private class FakeCatalog(
        private val data: ShelfReadSnapshot,
    ) : BookCatalog {
        var snapshotCalls = 0
        var fail = false
        var deleted = false
        var batchPinCalls = 0
        var lastPinNames: List<String> = emptyList()
        var lastPinnedValue: Boolean? = null
        var batchPinResult = true

        override fun bookExists(name: String) = true
        override fun bookSize(name: String) = 0L
        override fun epubTitle(name: String): String? = null
        override fun books(): List<ShelfBook> = data.books
        override fun shelfSnapshot(): ShelfReadSnapshot {
            snapshotCalls++
            if (fail) throw IllegalStateException("storage unavailable")
            return data
        }
        override fun setPinned(name: String, pinned: Boolean) = Unit
        override fun updatePinned(names: Collection<String>, pinned: Boolean): Boolean {
            batchPinCalls++
            lastPinNames = names.toList()
            lastPinnedValue = pinned
            return batchPinResult
        }
        override fun deleteBook(name: String): Boolean {
            deleted = true
            return true
        }
        override fun openBook(name: String): Book = throw UnsupportedOperationException()
        override fun cachedWordCount(name: String): Long? = data.wordCounts[name]
        override fun countWords(name: String): Long? = null
        override fun cacheWordCount(name: String, count: Long) = Unit
        override fun bookSeconds(name: String) = 0
    }
}
