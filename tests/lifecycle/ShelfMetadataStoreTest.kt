package com.dsh.watchreader.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 书架批量读取不改变原有键语义，并只返回请求的书。 */
class ShelfMetadataStoreTest {
    private val fake = FakeSharedPreferences(
        mapOf(
            "pin:a.txt" to true,
            "pin:b.epub" to false,
            "ch:a.txt" to 3,
            "of:a.txt" to 128,
            "pc:a.txt" to 44,
            "ct:a.txt" to "第三章",
            "t:a.txt" to 999L,
            "sec:a.txt" to 120,
            "ch:b.epub" to 1,
            "of:b.epub" to 2,
            "pc:b.epub" to 3,
            "sec:b.epub" to 30,
            "ch:未请求.txt" to 9,
        ),
    )
    private val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))

    @Test
    fun readsPinnedProgressAndSecondsForRequestedBooksOnly() {
        val snapshot = stores.shelfMetadata.read(listOf("a.txt", "b.epub", "缺失.txt"))

        assertEquals(setOf("a.txt"), snapshot.pinned)
        assertFalse("b.epub" in snapshot.pinned)
        val a = snapshot.progress.getValue("a.txt")
        assertEquals(3, a.chapter)
        assertEquals(128, a.offset)
        assertEquals(44, a.percent)
        assertEquals("第三章", a.title)
        assertEquals(999L, a.lastRead)
        assertEquals(120, snapshot.seconds["a.txt"])
        assertEquals(30, snapshot.seconds["b.epub"])
        assertFalse("未请求.txt" in snapshot.progress)
        assertFalse("缺失.txt" in snapshot.progress)
    }

    @Test
    fun collectionsAndAutoIgnoreAreReadTogether() {
        assertTrue(stores.collections.assign("a.txt", "合集"))
        stores.collections.setAutoIgnored("b.epub", true)
        val snapshot = stores.collections.snapshot()
        assertEquals(listOf("a.txt"), snapshot.collections.single().books)
        assertEquals(setOf("b.epub"), snapshot.autoIgnored)
    }

    @Test
    fun wordCountBatchReadsOnlyRequestedNames() {
        fake.values["a.txt"] = "10|20|100"
        fake.values["b.epub"] = "2|30|2000|-1"
        fake.values["未请求.txt"] = "1|2|3"
        val wordCounts = WordCountDataStore(PreferenceFiles.of(fake))
        val result = wordCounts.readAll(listOf("a.txt", "b.epub"))
        assertEquals(setOf("a.txt", "b.epub"), result.keys)
        assertEquals("10|20|100", result["a.txt"])
    }
}
