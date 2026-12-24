package com.dsh.watchreader.data.preferences

import com.dsh.watchreader.Bookmark
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceStoresTest {
    private val fake = FakeSharedPreferences()
    private val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))

    @Test
    fun readsLegacyKeysWithoutMigration() {
        val legacy = FakeSharedPreferences(
            mapOf(
                "font" to 18,
                "line" to 150,
                "ch:a.txt" to 3,
                "of:a.txt" to 42,
                "pc:a.txt" to 25,
                "ct:a.txt" to "第三章",
                "t:a.txt" to 123L,
                "sec_total" to 300,
                "sec:a.txt" to 120,
                "d:2026-12-09" to 60,
                "bm:a.txt" to "[{\"ch\":1,\"of\":2,\"pc\":3,\"ti\":\"t\",\"sn\":\"s\",\"at\":4}]",
                "pin:a.txt" to true,
            ),
        )
        val old = ReaderStores.withAccess(PreferenceFiles.of(legacy))
        assertEquals(18, old.settings.read().fontSize)
        assertEquals(150, old.settings.read().lineSpacing)
        assertEquals(3, old.progress.read("a.txt").chapter)
        assertEquals(42, old.progress.read("a.txt").offset)
        assertEquals("第三章", old.progress.read("a.txt").title)
        assertEquals(300, old.statistics.totalSeconds())
        assertEquals(120, old.statistics.bookSeconds("a.txt"))
        assertEquals(60, old.statistics.daySeconds("2026-12-09"))
        assertEquals(1, old.bookmarks.list("a.txt").size)
        assertTrue(old.shelf.pinned("a.txt"))
    }

    @Test
    fun progressSaveWritesAllKeysInOneCommitAndIsReadable() {
        assertTrue(stores.progress.save("a.txt", 2, 128, 33, "第二章", nowMs = 999L))
        val progress = stores.progress.read("a.txt")
        assertEquals(2, progress.chapter)
        assertEquals(128, progress.offset)
        assertEquals(33, progress.percent)
        assertEquals("第二章", progress.title)
        assertEquals(999L, progress.lastRead)
        assertEquals(1, fake.commits)
        assertEquals(0, fake.applies)
    }

    @Test
    fun deferredProgressSaveUsesApplyAndStillWritesAllKeys() {
        assertTrue(stores.progress.save("a.txt", 4, 88, 44, "第四章", nowMs = 1000L, durable = false))
        val progress = stores.progress.read("a.txt")
        assertEquals(4, progress.chapter)
        assertEquals(88, progress.offset)
        assertEquals(44, progress.percent)
        assertEquals("第四章", progress.title)
        assertEquals(1000L, progress.lastRead)
        assertEquals(1, fake.applies)
    }

    @Test
    fun failedProgressCommitDoesNotPartiallyUpdate() {
        fake.values["ch:a.txt"] = 1
        fake.values["of:a.txt"] = 10
        fake.failNextCommit = true
        assertFalse(stores.progress.save("a.txt", 5, 500, 50, "第五章"))
        assertEquals(1, stores.progress.read("a.txt").chapter)
        assertEquals(10, stores.progress.read("a.txt").offset)
    }

    @Test
    fun clearProgressRemovesOnlyThatBooksLocationKeys() {
        stores.progress.save("a.txt", 3, 120, 45, "第三章", nowMs = 500L)
        stores.progress.save("keep.txt", 2, 30, 20, "第二章", nowMs = 600L)
        fake.values[ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX + "a.txt"] = 99

        assertTrue(stores.progress.clear("a.txt"))

        val cleared = stores.progress.read("a.txt")
        assertEquals(0, cleared.chapter)
        assertEquals(0, cleared.offset)
        assertEquals(0, cleared.percent)
        assertEquals("", cleared.title)
        assertEquals(0L, cleared.lastRead)
        assertFalse(fake.values.containsKey(ReadingPreferenceKeys.LEGACY_OFFSET_PREFIX + "a.txt"))
        assertEquals(2, stores.progress.read("keep.txt").chapter)
        assertEquals("第二章", stores.progress.read("keep.txt").title)
    }

    @Test
    fun statisticsWriteTotalBookAndDaysTogether() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = ZonedDateTime.of(2026, 12, 9, 23, 59, 30, 0, zone).toInstant().toEpochMilli()
        val now = start + 90_000
        assertTrue(stores.statistics.recordReading("a.txt", 90, start, nowMs = now, zone = zone))
        assertEquals(90, stores.statistics.totalSeconds())
        assertEquals(90, stores.statistics.bookSeconds("a.txt"))
        assertEquals(30, stores.statistics.daySeconds("2026-12-09"))
        assertEquals(60, stores.statistics.daySeconds("2026-12-10"))
        assertEquals(1, fake.commits)
    }

    @Test
    fun dailyBookDetailTracksSecondsAndForwardProgress() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(stores.statistics.ensureLastPercent("a.txt", 0))
        assertTrue(stores.statistics.recordReading("a.txt", 30, start, nowMs = start + 30_000, zone = zone, percent = 4))
        assertTrue(stores.statistics.recordReading("a.txt", 30, start + 30_000, nowMs = start + 60_000, zone = zone, percent = 6))

        val day = stores.statistics.dayBookStats().single()
        assertEquals("2026-12-09", day.date)
        assertEquals("a.txt", day.book)
        assertEquals(60, day.seconds)
        assertEquals(6, day.progress)
    }

    @Test
    fun dailyProgressSplitsAcrossMidnight() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = ZonedDateTime.of(2026, 12, 9, 23, 59, 30, 0, zone).toInstant().toEpochMilli()
        assertTrue(stores.statistics.ensureLastPercent("a.txt", 0))
        assertTrue(
            stores.statistics.recordReading(
                "a.txt", 90, start, nowMs = start + 90_000, zone = zone, percent = 9,
            ),
        )
        val days = stores.statistics.dayBookStats().associateBy { it.date }
        assertEquals(30, days.getValue("2026-12-09").seconds)
        assertEquals(3, days.getValue("2026-12-09").progress)
        assertEquals(60, days.getValue("2026-12-10").seconds)
        assertEquals(6, days.getValue("2026-12-10").progress)
    }

    @Test
    fun baselineIsWrittenOnlyOnceAndProgressDoesNotDoubleCount() {
        assertTrue(stores.statistics.ensureLastPercent("a.txt", 5))
        assertTrue(stores.statistics.ensureLastPercent("a.txt", 40))
        val zone = ZoneId.of("Asia/Shanghai")
        val start = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(
            stores.statistics.recordReading(
                "a.txt", 30, start, nowMs = start + 30_000, zone = zone, percent = 7,
            ),
        )
        assertEquals(2, stores.statistics.dayBookStats().single().progress)
    }

    @Test
    fun oldDailyDetailsAreKeptForever() {
        val zone = ZoneId.of("Asia/Shanghai")
        val oldStart = ZonedDateTime.of(2026, 1, 2, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(stores.statistics.ensureLastPercent("a.txt", 0))
        assertTrue(
            stores.statistics.recordReading(
                "a.txt", 30, oldStart, nowMs = oldStart + 30_000, zone = zone, percent = 10,
            ),
        )
        val future = ZonedDateTime.of(2032, 1, 2, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(
            stores.statistics.recordReading(
                "a.txt", 30, future, nowMs = future + 30_000, zone = zone, percent = 11,
            ),
        )
        assertEquals(30, stores.statistics.daySeconds("2026-01-02"))
        val old = stores.statistics.dayBookStats().first { it.date == "2026-01-02" }
        assertEquals(30, old.seconds)
        assertEquals(10, old.progress)
    }

    @Test
    fun sameChunkIdIsNeverCountedTwice() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(stores.statistics.recordReading("a.txt", 30, now - 30_000, "chunk-1", now, zone))
        assertTrue(stores.statistics.recordReading("a.txt", 30, now - 30_000, "chunk-1", now + 1_000, zone))
        assertEquals(30, stores.statistics.totalSeconds())
        assertEquals(30, stores.statistics.bookSeconds("a.txt"))
        assertTrue(stores.statistics.isSettled("chunk-1"))
    }

    @Test
    fun commitFailureLeavesNoPartialStatisticsAndCanRetry() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        fake.failNextCommit = true
        assertFalse(stores.statistics.recordReading("a.txt", 30, now - 30_000, "chunk-2", now, zone))
        assertEquals(0, stores.statistics.totalSeconds())
        assertFalse(stores.statistics.isSettled("chunk-2"))
        assertTrue(stores.statistics.recordReading("a.txt", 30, now - 30_000, "chunk-2", now + 1_000, zone))
        assertEquals(30, stores.statistics.totalSeconds())
    }

    @Test
    fun pendingChunkJournalRoundTripsAndRemovesById() {
        val chunk = PendingReadingChunk("id-1", "a.txt", 12, 1000L)
        assertTrue(stores.sessions.appendPending(chunk))
        assertEquals(listOf(chunk), stores.sessions.pendingChunks())
        assertTrue(stores.sessions.removePending("id-1"))
        assertTrue(stores.sessions.pendingChunks().isEmpty())
        assertNull(fake.values[ReadingPreferenceKeys.PENDING_CHUNKS])
    }

    @Test
    fun corruptPendingChunksAreDroppedInsteadOfInflatingStats() {
        fake.values[ReadingPreferenceKeys.PENDING_CHUNKS] = """
            [
              {"id":"ok","book":"a.txt","seconds":10,"start":1000,"pct":5},
              {"id":"huge","book":"a.txt","seconds":999999999,"start":1000,"pct":5},
              {"id":"blank","book":"","seconds":10,"start":1000,"pct":5},
              {"id":"badpct","book":"a.txt","seconds":10,"start":1000,"pct":101},
              {"id":"badstart","book":"a.txt","seconds":10,"start":-1,"pct":5}
            ]
        """.trimIndent()
        val pending = stores.sessions.pendingChunks()
        assertEquals(1, pending.size)
        assertEquals("ok", pending.single().id)
    }

    @Test
    fun recordReadingRejectsBlankBookAndPerDayOverflowWithoutPartialWrite() {
        assertFalse(stores.statistics.recordReading("", 30, 1000, nowMs = 31_000))
        val zone = ZoneId.of("Asia/Shanghai")
        val start = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        fake.values["d:2026-12-09"] = Int.MAX_VALUE - 5
        assertFalse(
            stores.statistics.recordReading(
                "a.txt", 10, start, nowMs = start + 10_000, zone = zone,
            ),
        )
        assertEquals(0, stores.statistics.totalSeconds())
        assertEquals(0, stores.statistics.bookSeconds("a.txt"))
        assertEquals(Int.MAX_VALUE - 5, stores.statistics.daySeconds("2026-12-09"))
    }

    @Test
    fun sessionMarkerAndLastBookUseLegacyKeys() {
        assertTrue(stores.sessions.start("a.txt"))
        assertEquals("a.txt", stores.sessions.resumeBook())
        assertTrue(stores.sessions.isActive())
        assertTrue(stores.sessions.stop())
        assertNull(stores.sessions.resumeBook())
        assertEquals("a.txt", stores.sessions.lastBook())
        assertEquals("a.txt", fake.values["lastbook"])
        assertEquals(false, fake.values["reading"])
    }

    @Test
    fun bookmarksKeepLegacyJsonShapeAndDeduplicateNearOffsets() {
        fake.values["bm:a.txt"] = "[{\"ch\":1,\"of\":2,\"pc\":3,\"ti\":\"旧\",\"sn\":\"片段\",\"at\":4}]"
        assertEquals(1, stores.bookmarks.list("a.txt").size)
        assertFalse(stores.bookmarks.add("a.txt", Bookmark(1, 10, 4, "近", "近", 5)))
        assertTrue(stores.bookmarks.add("a.txt", Bookmark(2, 100, 10, "新", "新片段", 6)))
        assertEquals(2, stores.bookmarks.list("a.txt").size)
        assertTrue(fake.values["bm:a.txt"] is String)
        stores.bookmarks.remove("a.txt", 1, 2)
        assertEquals(listOf(100), stores.bookmarks.list("a.txt").map { it.offset })
    }


    @Test
    fun txtChapterLimitDefaultsClampsPersistsAndRestores() {
        assertEquals(8000, stores.settings.read().txtChapterLimit)

        stores.settings.setTxtChapterLimit(500)
        assertEquals(1000, stores.settings.read().txtChapterLimit)
        stores.settings.setTxtChapterLimit(9000)
        assertEquals(8000, stores.settings.read().txtChapterLimit)
        stores.settings.setTxtChapterLimit(3500)
        assertEquals(3500, stores.settings.read().txtChapterLimit)

        val backup = stores.settings.backupValues()
        assertEquals(3500, backup[ReadingPreferenceKeys.TXT_CHAPTER_LIMIT])
        val high = stores.settings.prepareRestore(mapOf(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT to 12000))
        assertEquals(8000, high.puts[ReadingPreferenceKeys.TXT_CHAPTER_LIMIT])
        assertTrue(high.warnings.isNotEmpty())
        val wrongType = stores.settings.prepareRestore(mapOf(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT to "3500"))
        assertFalse(wrongType.puts.containsKey(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT))
        assertTrue(wrongType.warnings.isNotEmpty())
    }

    @Test
    fun recentOnTopDefaultsOffAndBacksUpAsBoolean() {
        assertFalse(stores.settings.read().recentOnTop)

        stores.settings.setRecentOnTop(true)
        assertTrue(stores.settings.read().recentOnTop)
        assertEquals(true, stores.settings.backupValues()[ReadingPreferenceKeys.RECENT_ON_TOP])

        val restore = stores.settings.prepareRestore(
            mapOf(ReadingPreferenceKeys.RECENT_ON_TOP to false),
        )
        assertEquals(false, restore.puts[ReadingPreferenceKeys.RECENT_ON_TOP])

        val wrongType = stores.settings.prepareRestore(
            mapOf(ReadingPreferenceKeys.RECENT_ON_TOP to "true"),
        )
        assertFalse(wrongType.puts.containsKey(ReadingPreferenceKeys.RECENT_ON_TOP))
        assertTrue(wrongType.warnings.isNotEmpty())
    }

    @Test
    fun shelfSortModeDefaultsToRecentClampsPersistsAndRestores() {
        assertEquals(0, stores.settings.read().shelfSortMode)

        stores.settings.setShelfSortMode(2)
        assertEquals(2, stores.settings.read().shelfSortMode)
        assertEquals(2, stores.settings.backupValues()[ReadingPreferenceKeys.SHELF_SORT_MODE])

        stores.settings.setShelfSortMode(99)
        assertEquals(3, stores.settings.read().shelfSortMode)
        stores.settings.setShelfSortMode(-1)
        assertEquals(0, stores.settings.read().shelfSortMode)

        val high = stores.settings.prepareRestore(
            mapOf(ReadingPreferenceKeys.SHELF_SORT_MODE to 12),
        )
        assertEquals(3, high.puts[ReadingPreferenceKeys.SHELF_SORT_MODE])
        assertTrue(high.warnings.isNotEmpty())
        val wrongType = stores.settings.prepareRestore(
            mapOf(ReadingPreferenceKeys.SHELF_SORT_MODE to "TITLE"),
        )
        assertFalse(wrongType.puts.containsKey(ReadingPreferenceKeys.SHELF_SORT_MODE))
        assertTrue(wrongType.warnings.isNotEmpty())
    }

    @Test
    fun settingsMigrateAutoSpeedAndLegacyUiScale() {
        val legacy = FakeSharedPreferences(mapOf("autospeed" to 3, "uiscale" to 150))
        val old = ReaderStores.withAccess(PreferenceFiles.of(legacy))
        assertEquals(140, old.settings.read().autoSpeed)
        assertEquals(440, old.settings.read().dpi)
    }
}
