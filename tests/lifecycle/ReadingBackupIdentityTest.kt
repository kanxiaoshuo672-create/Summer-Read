package com.dsh.watchreader.backup

import com.dsh.watchreader.backup.ReadingBackupRepository
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.contracts.BookPublishResult
import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.ReadingPreferenceKeys
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.ShelfPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/** 备份/恢复格式对稳定书籍身份的兼容性。 */
class ReadingBackupIdentityTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val today = "2026-12-09"

    private val noFiles = object : BookFileAccess {
        override fun bookDirectory(): File = File(".")
        override fun bookFiles(): List<File> = emptyList()
        override fun bookFile(name: String): File? = null
        override fun publish(temp: File, target: File, overwrite: Boolean): BookPublishResult =
            BookPublishResult.Failed
        override fun publishUnique(
            temp: File,
            directory: File,
            preferred: File,
            keepBoth: Boolean,
        ): BookPublishResult = BookPublishResult.Failed
        override fun delete(target: File): Boolean = false
        override fun exists(target: File): Boolean = false
        override fun size(target: File): Long = 0L
    }

    @Test
    fun fullStatsBackupKeepsSameNamedBooksSeparateByBookId() {
        val stats = StatsBackup(
            totalSeconds = 30,
            days = listOf(ReadingBackupDay(today, 30)),
            books = listOf(
                StatsBookSeconds("same.txt", 10, "book-1"),
                StatsBookSeconds("same.txt", 20, "book-2"),
            ),
            dayBooks = listOf(
                ReadingBackupDayBook(today, "same.txt", 10, 1, "book-1"),
                ReadingBackupDayBook(today, "same.txt", 20, 2, "book-2"),
            ),
            lastPercent = listOf(
                StatsLastPercent("same.txt", 1, "book-1"),
                StatsLastPercent("same.txt", 2, "book-2"),
            ),
        )
        val encoded = FullBackupStatsCodec.encodeStats(stats)
        val parsed = FullBackupStatsCodec.parseStats(encoded, now, zone)
        assertEquals(listOf("book-1", "book-2"), parsed.books.map { it.bookId })
        assertEquals(listOf(10, 20), parsed.books.map { it.seconds })
        assertEquals(listOf("book-1", "book-2"), parsed.dayBooks.map { it.bookId })
        assertEquals(listOf("book-1", "book-2"), parsed.lastPercent.map { it.bookId })
    }

    @Test
    fun singleBackupKeepsSameNamedBooksSeparateByBookId() {
        val backup = ReadingBackup(
            format = ReadingBackupFormat.CURRENT,
            backupId = "backup-1",
            exportedAt = now,
            exportedAtText = null,
            timeZone = zone.id,
            totalSeconds = 30,
            days = listOf(ReadingBackupDay(today, 30)),
            books = listOf(
                ReadingBackupBook("same.txt", "TXT", 10, null, 10, null, "book-1"),
                ReadingBackupBook("same.txt", "TXT", 10, null, 20, null, "book-2"),
            ),
            lastBook = null,
            pending = emptyList(),
            dayBooks = listOf(
                ReadingBackupDayBook(today, "same.txt", 10, 1, "book-1"),
                ReadingBackupDayBook(today, "same.txt", 20, 2, "book-2"),
            ),
        )
        val json = ReadingBackupExporter.toJson(backup)
        val parsed = ReadingBackupValidator.parse(json, now, zone)
        assertTrue(parsed is ReadingBackupValidator.ParseResult.Success)
        val result = (parsed as ReadingBackupValidator.ParseResult.Success).backup
        assertEquals(listOf("book-1", "book-2"), result.books.map { it.bookId })
        assertEquals(listOf(10, 20), result.books.map { it.seconds })
        assertEquals(listOf("book-1", "book-2"), result.dayBooks.map { it.bookId })
    }

    @Test
    fun singleBackupSnapshotReadsStableIdentityStats() {
        val fake = FakeSharedPreferences(
            mapOf(
                ReadingPreferenceKeys.TOTAL_SECONDS to 100,
                ReadingPreferenceKeys.DAY_PREFIX + today to 100,
                ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + "a.epub" to "book-a",
                ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + "book-a" to "a.epub",
                ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + "book-a" to 100,
                ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + "$today|book-a" to 100,
                ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + "$today|book-a" to 4,
                ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX + "book-a" to 12,
            ),
        )
        val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))
        val repository = ReadingBackupRepository(SharedPreferencesReadingStore(stores.access))
        val snapshot = repository.snapshot()
        assertEquals("book-a", snapshot.books.getValue("a.epub").bookId)
        assertEquals(100, snapshot.books.getValue("a.epub").seconds)
        assertEquals("book-a", snapshot.dayBooks.single().bookId)
        assertEquals(4, snapshot.dayBooks.single().progress)
    }

    @Test
    fun fullRestoreKeepsSameNamedStatisticsUnderTheirBookIds() {
        val stores = ReaderStores.withAccess(PreferenceFiles.of(FakeSharedPreferences()))
        val shelf = ShelfPreferences(PreferenceFiles.of(FakeSharedPreferences()))
        val backup = StatsBackup(
            totalSeconds = 30,
            days = listOf(ReadingBackupDay(today, 30)),
            books = listOf(
                StatsBookSeconds("same.txt", 10, "book-1"),
                StatsBookSeconds("same.txt", 20, "book-2"),
            ),
            dayBooks = listOf(
                ReadingBackupDayBook(today, "same.txt", 10, 1, "book-1"),
                ReadingBackupDayBook(today, "same.txt", 20, 2, "book-2"),
            ),
            lastPercent = listOf(
                StatsLastPercent("same.txt", 1, "book-1"),
                StatsLastPercent("same.txt", 2, "book-2"),
            ),
        )
        val plan = FullRestorePlan(
            selection = BackupSelection.of(BackupCategory.READING_STATS),
            preview = FullRestorePreview(
                fileName = "backup.zip", createdAt = 1, appVersion = "9.4.2", formatVersion = 1,
                availableCategories = BackupCategory.entries, selectedCategories = emptyList(),
                counts = emptyMap(), bookCount = 0, matchedBooks = 0, missingBooks = 0,
                conflictBooks = 0, bookmarkCount = 0, progressCount = 0, readingRecordCount = 0,
                settingCount = 0, pendingBookmarks = 0, pendingProgress = 0, warnings = emptyList(),
            ),
            shelfPlan = null,
            statsPlan = StatsRestorePlan(backup),
            bookmarksPlan = null,
            progressPlan = null,
            settingsPlan = null,
        )
        val restorer = FullBackupPreferenceRestorer(stores, shelf)
        restorer.write(plan, emptySet(), mutableListOf(), null) {}
        restorer.write(plan, emptySet(), mutableListOf(), null) {}
        val snapshot = stores.statistics.snapshotForBackup()
        assertEquals(30, snapshot.totalSeconds)
        assertEquals(10, snapshot.bookSecondsById.getValue("book-1"))
        assertEquals(20, snapshot.bookSecondsById.getValue("book-2"))
        assertEquals(2, snapshot.dayBooksById.size)
        assertEquals(2, snapshot.lastPercentById.size)
    }

    @Test
    fun singleBackupSnapshotListsBothSameNamedIdentities() {
        val fake = FakeSharedPreferences(
            mapOf(
                ReadingPreferenceKeys.TOTAL_SECONDS to 30,
                ReadingPreferenceKeys.DAY_PREFIX + today to 30,
                ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + "same.epub" to "book-1",
                ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + "book-1" to "same.epub",
                ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + "book-2" to "same.epub",
                ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + "book-1" to 10,
                ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + "book-2" to 20,
                ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + "$today|book-1" to 10,
                ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + "$today|book-2" to 20,
            ),
        )
        val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))
        val snapshot = ReadingBackupRepository(SharedPreferencesReadingStore(stores.access)).snapshot()
        val byId = snapshot.bookList.associateBy { it.bookId }
        assertEquals(10, byId.getValue("book-1").seconds)
        assertEquals(20, byId.getValue("book-2").seconds)
        assertEquals(20, snapshot.dayBooks.first { it.bookId == "book-2" }.seconds)
    }

    @Test
    fun legacyJsonRestoreClearsMigrationStateSoRestoredStatsRemigrate() {
        val fake = FakeSharedPreferences(
            mapOf(
                ReadingPreferenceKeys.TOTAL_SECONDS to 50,
                ReadingPreferenceKeys.DAY_PREFIX + today to 50,
                ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "a.txt" to 50,
                ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + "a.txt" to "id-a",
                ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + "id-a" to "a.txt",
                ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + "id-a" to 50,
                ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + "$today|a.txt" to 50,
                ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX + "$today|a.txt" to 3,
                ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX +
                    ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "a.txt" to true,
                ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX +
                    ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + "$today|a.txt" to true,
                ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX +
                    ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX + "$today|a.txt" to true,
                ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION to true,
            ),
        )
        val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))
        val repository = ReadingBackupRepository(SharedPreferencesReadingStore(stores.access))
        val plan = statsRestorePlan(
            books = listOf(
                ReadingBackupBook("a.txt", null, null, null, 100, null),
            ),
            dayBooks = listOf(ReadingBackupDayBook(today, "a.txt", 100, 4)),
        )
        assertTrue(repository.apply(plan))
        assertEquals(100, fake.getInt(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "a.txt", 0))

        assertTrue(stores.statistics.migrateLegacy(setOf("a.txt")))
        assertEquals(100, stores.statistics.bookSecondsById("id-a"))
        val detail = stores.statistics.dayBookStats().single { it.bookId == "id-a" }
        assertEquals(100, detail.seconds)
        assertEquals(4, detail.progress)
    }

    @Test
    fun jsonRestoreKeepsSameNamedBookIdsSeparateFromLocalAlias() {
        val fake = FakeSharedPreferences(
            mapOf(
                ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + "same.txt" to "local-1",
                ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + "local-1" to "same.txt",
            ),
        )
        val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))
        val repository = ReadingBackupRepository(SharedPreferencesReadingStore(stores.access))
        val plan = statsRestorePlan(
            books = listOf(
                ReadingBackupBook("same.txt", "TXT", 10, null, 10, null, "book-1"),
                ReadingBackupBook("same.txt", "TXT", 10, null, 20, null, "book-2"),
            ),
            dayBooks = listOf(
                ReadingBackupDayBook(today, "same.txt", 10, 1, "book-1"),
                ReadingBackupDayBook(today, "same.txt", 20, 2, "book-2"),
            ),
        )
        assertTrue(repository.apply(plan))
        assertEquals(10, stores.statistics.bookSecondsById("book-1"))
        assertEquals(20, stores.statistics.bookSecondsById("book-2"))
        assertEquals("local-1", stores.identities.idOf("same.txt"))
        assertEquals(2, stores.statistics.dayBookStats().count { it.bookId.startsWith("book-") })
    }

    @Test
    fun fullRestoreVerifierAcceptsDailyDetailsOrderedByBookId() {
        val stores = ReaderStores.withAccess(PreferenceFiles.of(FakeSharedPreferences()))
        val shelf = ShelfPreferences(PreferenceFiles.of(FakeSharedPreferences()))
        val backup = StatsBackup(
            totalSeconds = 30,
            days = listOf(ReadingBackupDay(today, 30)),
            books = listOf(
                StatsBookSeconds("z.txt", 10, "id-a"),
                StatsBookSeconds("a.txt", 20, "id-z"),
            ),
            dayBooks = listOf(
                ReadingBackupDayBook(today, "a.txt", 10, 1, "id-z"),
                ReadingBackupDayBook(today, "z.txt", 20, 2, "id-a"),
            ),
            lastPercent = listOf(
                StatsLastPercent("z.txt", 1, "id-a"),
                StatsLastPercent("a.txt", 2, "id-z"),
            ),
        )
        val parsed = FullBackupStatsCodec.parseStats(
            FullBackupStatsCodec.encodeStats(backup), now, zone,
        )
        val plan = fullStatsPlan(parsed)
        FullBackupPreferenceRestorer(stores, shelf)
            .write(plan, emptySet(), mutableListOf(), null) {}
        val actual = stores.statistics.snapshotForBackup()
        assertEquals(listOf("id-a", "id-z"), actual.dayBooksById.map { it.bookId })
        // 走真实的恢复后复核（FullBackupTransaction 在提交前也会调用它）。
        FullBackupRestoreVerifier(noFiles, stores, shelf).verify(
            fullStatsPlan(parsed), emptySet(),
        )
    }

    @Test
    fun migratedLegacyStatsAreNotExportedAgainAsGhostBook() {
        val fake = FakeSharedPreferences(
            mapOf(
                ReadingPreferenceKeys.TOTAL_SECONDS to 60,
                ReadingPreferenceKeys.DAY_PREFIX + today to 60,
                ReadingPreferenceKeys.BOOK_SECONDS_PREFIX + "old.txt" to 60,
                ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX + "$today|old.txt" to 60,
                ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + "id-old" to "历史汇总：old.txt",
                ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + "id-old" to 60,
                ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + "$today|id-old" to 60,
            ),
        )
        val snapshot = ReadingBackupRepository(
            SharedPreferencesReadingStore(ReaderStores.withAccess(PreferenceFiles.of(fake)).access),
        ).snapshot()
        assertEquals(listOf("id-old"), snapshot.bookList.map { it.bookId })
        assertEquals(60, snapshot.bookList.single().seconds)
        assertTrue(snapshot.books.keys.none { it == "old.txt" })
    }

    private fun fullStatsPlan(backup: StatsBackup): FullRestorePlan {
        val preview = FullRestorePreview(
            fileName = "backup.zip",
            createdAt = now,
            appVersion = "9.4.2",
            formatVersion = 1,
            availableCategories = listOf(BackupCategory.READING_STATS),
            selectedCategories = listOf(BackupCategory.READING_STATS),
            counts = mapOf(BackupCategory.READING_STATS to backup.recordCount),
            bookCount = 0,
            matchedBooks = 0,
            missingBooks = 0,
            conflictBooks = 0,
            bookmarkCount = 0,
            progressCount = 0,
            readingRecordCount = backup.recordCount,
            settingCount = 0,
            pendingBookmarks = 0,
            pendingProgress = 0,
            warnings = emptyList(),
        )
        return FullRestorePlan(
            selection = BackupSelection.of(BackupCategory.READING_STATS),
            preview = preview,
            shelfPlan = null,
            statsPlan = StatsRestorePlan(backup),
            bookmarksPlan = null,
            progressPlan = null,
            settingsPlan = null,
        )
    }

    private fun statsRestorePlan(
        books: List<ReadingBackupBook>,
        dayBooks: List<ReadingBackupDayBook> = emptyList(),
    ): ReadingRestorePlan {
        val total = books.sumOf { it.seconds.coerceAtLeast(0) }
        return ReadingRestorePlan(
            format = ReadingBackupFormat.CURRENT,
            backupId = "backup-1",
            days = listOf(ReadingBackupDay(today, total)),
            books = books,
            totalSeconds = total,
            progressWrites = emptyList(),
            pending = emptyList(),
            lastBook = null,
            readingActive = false,
            replaceProgress = true,
            replaceLastBook = true,
            matches = emptyList(),
            localOnly = emptyList(),
            preview = ReadingBackupPreview(
                format = ReadingBackupFormat.CURRENT,
                backupId = "backup-1",
                exportedAt = now,
                totalSeconds = total,
                dayCount = 1,
                bookCount = books.size,
                progressCount = 0,
                lastBookName = null,
                dayBookCount = dayBooks.size,
            ),
            collections = null,
            dayBooks = dayBooks,
        )
    }
}
