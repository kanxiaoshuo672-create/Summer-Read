package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LibrarySnapshotCacheTest {
    private fun book(name: String) = ShelfBook(name, false, ReadingProgress(0, 0, 0, "", 0), 0)

    private fun snapshot(): LibrarySnapshot {
        val all = listOf(book("a.txt"), book("b.epub"))
        return LibrarySnapshot(
            all = all,
            groups = listOf(
                BookGroup("b:a.txt", "a", listOf(all[0]), auto = false, manual = false),
                BookGroup("b:b.epub", "b", listOf(all[1]), auto = false, manual = false),
            ),
            wordCounts = mapOf("a.txt" to 100L),
            totalSeconds = 60,
            collectionCount = 0,
            collections = emptyList(),
            autoIgnored = emptySet(),
            loadedAtMs = 1L,
        )
    }

    @Test
    fun takeCountsHitAndMissAndKeepsSnapshot() {
        val cache = LibrarySnapshotCache()
        assertNull(cache.take())
        val stored = snapshot()
        cache.store(stored)
        assertSame(stored, cache.take())
        assertEquals(LibraryCacheStats(hits = 1, misses = 1, stores = 1), cache.stats())
    }

    @Test
    fun wordCountBatchUpdatesOnlyCountsAndInvalidateDropsSnapshot() {
        val cache = LibrarySnapshotCache()
        cache.store(snapshot())
        val updated = cache.updateWordCounts(mapOf("b.epub" to 200L))
        assertEquals(setOf("a.txt", "b.epub"), updated?.wordCounts?.keys)
        assertEquals(200L, cache.take()?.wordCounts?.get("b.epub"))

        cache.invalidate()
        assertNull(cache.take())
    }

    @Test
    fun staleWordCountUpdateDoesNotResurrectInvalidatedSnapshot() {
        val cache = LibrarySnapshotCache()
        cache.store(snapshot())
        cache.invalidate()
        assertNull(cache.updateWordCounts(mapOf("a.txt" to 99L)))
        assertNull(cache.take())
    }
}
