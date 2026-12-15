package com.dsh.watchreader.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** 稳定 bookId、重命名、删除与旧版书名统计迁移。 */
class ReadingIdentityMigrationTest {
    private val fake = FakeSharedPreferences(
        mapOf(
            ReadingPreferenceKeys.TOTAL_SECONDS to 150,
            ReadingPreferenceKeys.DAY_PREFIX + "2026-12-09" to 150,
            ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "a.txt" to 120,
            ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "b.txt" to 30,
            ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX + "a.txt" to 40,
            ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + "2026-12-09|a.txt" to 90,
            ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX + "2026-12-09|a.txt" to 5,
        ),
    )
    private val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))

    private fun emptyStores(): ReaderStores =
        ReaderStores.withAccess(PreferenceFiles.of(FakeSharedPreferences()))

    @Test
    fun legacyBookNameStatisticsMigrateOnceAndOldKeysStay() {
        assertTrue(stores.identities.sync(listOf(BookIdentityScan("a.txt", "a"), BookIdentityScan("b.txt", "b"))))
        assertTrue(stores.statistics.migrateLegacy(setOf("a.txt", "b.txt")))
        assertEquals(120, stores.statistics.bookSeconds("a.txt"))
        assertEquals(30, stores.statistics.bookSeconds("b.txt"))
        assertEquals(150, stores.statistics.totalSeconds())
        assertEquals(5, stores.statistics.dayBookStats().single { it.book == "a.txt" }.progress)
        assertEquals(40, stores.statistics.lastPercentById(requireNotNull(stores.identities.idOf("a.txt"))))
        // 旧键保留用于回滚；再次迁移不得重复增加。
        assertEquals(120, fake.getInt(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "a.txt", 0))
        assertTrue(stores.statistics.migrateLegacy(setOf("a.txt", "b.txt")))
        assertEquals(120, stores.statistics.bookSeconds("a.txt"))
        assertEquals(150, stores.statistics.totalSeconds())
    }

    @Test
    fun unnamedLegacyHistoryIsPreservedAsAggregateInsteadOfGuessing() {
        fake.values[ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "missing.txt"] = 60
        fake.values[ReadingPreferenceKeys.TOTAL_SECONDS] = 210
        stores.identities.sync(listOf(BookIdentityScan("a.txt", "a")))
        assertTrue(stores.statistics.migrateLegacy(setOf("a.txt")))
        val byId = stores.statistics.bookStatsById()
        assertTrue(byId.values.any { it == 60 })
        assertTrue(byId.any { (id, seconds) -> id.startsWith("legacy:") && seconds == 60 })
        assertEquals(210, stores.statistics.totalSeconds())
        // 旧键不删，未知书名的历史仍可在兼容视图中读取。
        assertEquals(60, stores.statistics.bookSeconds("missing.txt"))
    }

    @Test
    fun sameDisplayNameDifferentIdsStayIndependent() {
        val stores = emptyStores()
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(stores.statistics.recordReading("same.txt", 10, now, bookId = "book-1"))
        assertTrue(stores.statistics.recordReading("same.txt", 20, now, bookId = "book-2"))
        assertEquals(10, stores.statistics.bookSecondsById("book-1"))
        assertEquals(20, stores.statistics.bookSecondsById("book-2"))
        assertEquals(30, stores.statistics.totalSeconds())
        val named = stores.statistics.bookStats()
        assertTrue(named.keys.any { it.startsWith("same.txt") })
        assertEquals(2, named.keys.count { it.startsWith("same.txt") })
    }

    @Test
    fun renameReusesIdentityThroughContentFingerprint() {
        val stores = emptyStores()
        val scans = listOf(BookIdentityScan("old.txt", "100:1000"))
        assertTrue(stores.identities.sync(scans))
        val id = requireNotNull(stores.identities.idOf("old.txt"))
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(stores.statistics.recordReading("old.txt", 30, now, bookId = id))
        assertTrue(stores.identities.sync(listOf(BookIdentityScan("new.txt", "100:1000"))))
        assertEquals(id, stores.identities.idOf("new.txt"))
        assertNull(stores.identities.idOf("old.txt"))
        assertEquals(30, stores.statistics.bookSecondsById(id))
        assertEquals(30, stores.statistics.bookSeconds("new.txt"))
    }

    @Test
    fun deletingFromShelfKeepsHistoryAndDifferentContentGetsNewIdentity() {
        val stores = emptyStores()
        assertTrue(stores.identities.sync(listOf(BookIdentityScan("a.txt", "size:one"))))
        val id = requireNotNull(stores.identities.idOf("a.txt"))
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(stores.statistics.recordReading("a.txt", 30, now, bookId = id))
        assertTrue(stores.identities.sync(emptyList()))
        assertEquals(30, stores.statistics.bookSecondsById(id))
        assertTrue(stores.statistics.bookStatsById().containsKey(id))
        assertTrue(stores.identities.sync(listOf(BookIdentityScan("a.txt", "size:two"))))
        val replacement = requireNotNull(stores.identities.idOf("a.txt"))
        assertNotEquals(id, replacement)
        assertEquals(30, stores.statistics.bookSecondsById(id))
    }

    @Test
    fun bookIdentitySyncDoesNotMergeTwoEqualFingerprints() {
        val stores = emptyStores()
        assertTrue(stores.identities.sync(listOf(
            BookIdentityScan("one.txt", "same"), BookIdentityScan("two.txt", "same"),
        )))
        assertNotEquals(stores.identities.idOf("one.txt"), stores.identities.idOf("two.txt"))
        // 删除后同名同内容恢复，指纹只能唯一匹配时复用。
        val first = requireNotNull(stores.identities.idOf("one.txt"))
        assertTrue(stores.identities.sync(emptyList()))
        assertTrue(stores.identities.sync(listOf(BookIdentityScan("one.txt", "same"))))
        // 两个旧身份共享同一指纹时不能随机挑选。
        assertNotEquals(first, stores.identities.idOf("one.txt"))
    }

    @Test
    fun unlinkAndReaddReusesSameIdentityOnlyForSameContent() {
        val stores = emptyStores()
        val first = requireNotNull(stores.identities.ensure("a.txt", "size:same"))
        assertTrue(stores.identities.unlink("a.txt"))
        assertNull(stores.identities.idOf("a.txt"))
        assertEquals(first, stores.identities.ensure("a.txt", "size:same"))
        assertTrue(stores.identities.unlink("a.txt"))
        val replacement = requireNotNull(stores.identities.ensure("a.txt", "size:new"))
        assertNotEquals(first, replacement)
    }

    @Test
    fun failedMigrationCommitCanBeRetriedWithoutLosingOrDoublingTime() {
        val localFake = FakeSharedPreferences(
            mapOf(
                ReadingPreferenceKeys.TOTAL_SECONDS to 50,
                ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "a.txt" to 50,
            ),
        )
        val stores = ReaderStores.withAccess(PreferenceFiles.of(localFake))
        assertTrue(stores.identities.sync(listOf(BookIdentityScan("a.txt", "a"))))
        localFake.failNextCommit = true
        assertTrue(!stores.statistics.migrateLegacy(setOf("a.txt")))
        assertTrue(stores.statistics.migrateLegacy(setOf("a.txt")))
        assertEquals(50, stores.statistics.bookSeconds("a.txt"))
        assertEquals(50, stores.statistics.totalSeconds())
    }

    @Test
    fun migrationMarkerFailureRetriesVerificationAndSetsMarker() {
        val localFake = FakeSharedPreferences(
            mapOf(
                ReadingPreferenceKeys.TOTAL_SECONDS to 50,
                ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "a.txt" to 50,
            ),
        )
        val stores = ReaderStores.withAccess(PreferenceFiles.of(localFake))
        assertTrue(stores.identities.sync(listOf(BookIdentityScan("a.txt", "a"))))
        localFake.failCommitAt = localFake.commits + 2 // 第 1 次写新数据，第 2 次写完成标记
        assertTrue(!stores.statistics.migrateLegacy(setOf("a.txt")))
        assertEquals(50, stores.statistics.bookSeconds("a.txt"))
        assertTrue(stores.statistics.migrateLegacy(setOf("a.txt")))
        assertEquals(50, stores.statistics.bookSeconds("a.txt"))
        assertEquals(50, stores.statistics.totalSeconds())
    }
}
