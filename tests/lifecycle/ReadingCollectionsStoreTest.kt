package com.dsh.watchreader.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingCollectionsStoreTest {
    private val fake = FakeSharedPreferences()
    private val store = ReaderStores.withAccess(PreferenceFiles.of(fake)).collections

    @Test
    fun assigningCreatesAndMovesBooks() {
        assertTrue(store.assign("a.epub", "星海"))
        assertEquals(listOf("a.epub"), store.list().single().books)
        assertTrue(store.assign("b.epub", "星海"))
        assertEquals(listOf("a.epub", "b.epub"), store.list().single().books)
        assertEquals("星海", store.collectionOf("b.epub")?.name)

        assertTrue(store.assign("b.epub", "另一套"))
        val groups = store.list().associate { it.name to it.books }
        assertEquals(listOf("a.epub"), groups["星海"])
        assertEquals(listOf("b.epub"), groups["另一套"])
    }

    @Test
    fun movingOutRemovesEmptyCollection() {
        store.assign("a.epub", "星海")
        assertTrue(store.assign("a.epub", null))
        assertTrue(store.list().isEmpty())
        assertNull(store.collectionOf("a.epub"))
    }

    @Test
    fun namesAreTrimmedDeduplicatedAndRejectedWhenInvalid() {
        assertTrue(store.assign("a.epub", "  星海  "))
        assertTrue(store.assign("b.epub", "星海"))
        assertEquals("星海", store.list().single().name)

        assertEquals(false, store.assign("a.epub", "   "))
        assertEquals(false, store.assign("a.epub", "x".repeat(41)))
        assertEquals("星海", store.collectionOf("a.epub")?.name)
    }

    @Test
    fun autoIgnoreIsPerBookAndPersists() {
        store.setAutoIgnored("a.epub", true)
        store.setAutoIgnored("b.epub", true)
        store.setAutoIgnored("a.epub", false)
        assertEquals(setOf("b.epub"), store.autoIgnored())
        store.setAutoIgnored("b.epub", false)
        assertTrue(store.autoIgnored().isEmpty())
    }

    @Test
    fun batchRemoveUsesOneCommitAndDropsEmptyCollections() {
        store.assign("a.epub", "星海")
        store.assign("b.epub", "星海")
        store.assign("c.epub", "另一套")
        val before = fake.commits

        assertTrue(store.removeFromCollections(listOf("a.epub", "b.epub", "a.epub", "缺失.epub")))

        assertEquals(1, fake.commits - before)
        assertEquals(listOf("另一套"), store.list().map { it.name })
        assertEquals(listOf("c.epub"), store.list().single().books)
    }

    @Test
    fun batchRemoveLeavesDataUnchangedWhenCommitFails() {
        store.assign("a.epub", "星海")
        fake.failNextCommit = true

        assertFalse(store.removeFromCollections(listOf("a.epub")))

        assertEquals(listOf("a.epub"), store.list().single().books)
    }

    @Test
    fun batchAutoIgnoreSetsEveryTargetInOneCommit() {
        store.setAutoIgnored("old.epub", true)
        val before = fake.commits

        assertTrue(store.setAutoIgnored(listOf("a.epub", "b.epub", "a.epub", ""), true))

        assertEquals(1, fake.commits - before)
        assertEquals(setOf("old.epub", "a.epub", "b.epub"), store.autoIgnored())
    }

    @Test
    fun batchAutoIgnoreFailureKeepsPreviousExemptions() {
        store.setAutoIgnored("old.epub", true)
        fake.failNextCommit = true

        assertFalse(store.setAutoIgnored(listOf("a.epub", "b.epub"), true))

        assertEquals(setOf("old.epub"), store.autoIgnored())
    }

    @Test
    fun batchAutoIgnoreCanUnignoreAllTargetsInOneCommit() {
        store.setAutoIgnored("a.epub", true)
        store.setAutoIgnored("b.epub", true)
        store.setAutoIgnored("c.epub", true)
        val before = fake.commits

        assertTrue(store.setAutoIgnored(listOf("a.epub", "b.epub"), false))

        assertEquals(1, fake.commits - before)
        assertEquals(setOf("c.epub"), store.autoIgnored())
    }

    @Test
    fun codecDropsCorruptEntriesInsteadOfEverything() {
        val raw = """[
            {"name":"星海","books":["a.epub","a.epub"]},
            {"name":"","books":["b.epub"]},
            {"oops":true},
            {"name":"空的","books":[]}
        ]"""
        val decoded = ReadingCollectionsCodec.decode(raw)
        assertEquals(1, decoded.size)
        assertEquals(listOf("a.epub"), decoded.single().books)
        assertTrue(ReadingCollectionsCodec.decode("not json").isEmpty())
    }
}
