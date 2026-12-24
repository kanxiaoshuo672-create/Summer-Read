package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.contracts.BookPublishResult

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingPreferenceKeys
import com.dsh.watchreader.data.preferences.SettingsDataStore
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FullBackupRestoreTest {
    private val today = LocalDate.now().toString()
    private val now = System.currentTimeMillis()
    private val root = Files.createTempDirectory("full-restore-test").toFile()
    private val sourceBooks = File(root, "source-books").apply { mkdirs() }
    private val targetBooks = File(root, "target-books").apply { mkdirs() }
    private val aText = "第一章 开始\n" + "甲".repeat(5000) + "\n第二章 继续\n" + "乙".repeat(5000)
    private val aFile = File(sourceBooks, "a.txt").apply { writeText(aText) }
    private val bFile = File(sourceBooks, "b.epub").apply { writeText("B content") }
    private lateinit var archive: File
    private lateinit var parsed: ParsedFullBackup

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun sourceSnapshot(): FullBackupSnapshot {
        fun book(name: String, file: File): BackupBookFile = BackupBookFile(
            name, bookFormatOf(name), file, file.length(), file.lastModified(),
            BookDigest.sha256(file), null,
        )
        val a = book("a.txt", aFile)
        val b = book("b.epub", bFile)
        val aIdentity = BackupBookIdentity(a.name, a.format, a.sizeBytes, a.sha256, null)
        val bIdentity = BackupBookIdentity(b.name, b.format, b.sizeBytes, b.sha256, null)
        val prefs = mapOf(
            ReadingPreferenceKeys.FONT_SIZE to 18,
            ReadingPreferenceKeys.LINE_SPACING to 170,
            ReadingPreferenceKeys.THEME to 2,
            ReadingPreferenceKeys.DPI to 320,
            ReadingPreferenceKeys.FONT_FACE to 1,
            ReadingPreferenceKeys.CLEAN_TEXT to true,
            ReadingPreferenceKeys.BRIGHTNESS to -1,
            ReadingPreferenceKeys.TAP_TO_PAGE to true,
            ReadingPreferenceKeys.HAPTICS to true,
            ReadingPreferenceKeys.HAPTIC_STRENGTH to 60,
            ReadingPreferenceKeys.AUTO_SPEED to 120,
            ReadingPreferenceKeys.CROWN_SENSITIVITY to 100,
            ReadingPreferenceKeys.CROWN_REVERSED to false,
            ReadingPreferenceKeys.TOUCH_SENSITIVITY to 100,
            ReadingPreferenceKeys.TXT_CHAPTER_LIMIT to 6000,
            ReadingPreferenceKeys.TOTAL_SECONDS to 600,
            "${ReadingPreferenceKeys.DAY_PREFIX}$today" to 600,
            "${ReadingPreferenceKeys.BOOK_SECONDS_PREFIX}a.txt" to 300,
            "${ReadingPreferenceKeys.BOOK_SECONDS_PREFIX}b.epub" to 300,
            "${ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX}$today|a.txt" to 600,
            "${ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX}$today|a.txt" to 5,
            "${ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX}a.txt" to 5,
            "${ReadingPreferenceKeys.BOOKMARK_PREFIX}a.txt" to
                """[{"ch":1,"of":20,"pc":10,"ti":"标题","sn":"摘录","at":123}]""",
            "${ReadingPreferenceKeys.CHAPTER_PREFIX}a.txt" to 1,
            "${ReadingPreferenceKeys.OFFSET_PREFIX}a.txt" to 20,
            "${ReadingPreferenceKeys.PERCENT_PREFIX}a.txt" to 10,
            "${ReadingPreferenceKeys.TITLE_PREFIX}a.txt" to "第二章",
            "${ReadingPreferenceKeys.LAST_READ_PREFIX}a.txt" to now - 1000,
            ReadingPreferenceKeys.LAST_BOOK to "a.txt",
            ReadingPreferenceKeys.READING_ACTIVE to false,
            "${ReadingPreferenceKeys.PINNED_PREFIX}a.txt" to true,
            ReadingPreferenceKeys.COLLECTIONS to """[{"name":"合集","books":["a.txt"]}]""",
            ReadingPreferenceKeys.AUTO_IGNORE to """["b.epub"]""",
        )
        val settings = SettingsDataStore(PreferenceFiles.of(FakeSharedPreferences(prefs)))
        return FullBackupSnapshot(
            selection = BackupSelection.all(),
            createdAt = now,
            createdAtText = "2026-12-12 12:00:00",
            timeZone = "Asia/Shanghai",
            readerPrefs = prefs,
            shelfViewPrefs = mapOf("library_view_custom_order" to """["b.epub","a.txt"]"""),
            shelf = ShelfBackup(
                books = listOf(
                    BackupShelfBook(aIdentity, true, "合集"),
                    BackupShelfBook(bIdentity, false, null),
                ),
                order = listOf("b.epub", "a.txt"),
                collections = listOf(ReadingCollection("合集", listOf("a.txt"))),
                autoIgnored = listOf("b.epub"),
            ),
            stats = StatsBackup(
                totalSeconds = 600,
                days = listOf(ReadingBackupDay(today, 600)),
                books = listOf(StatsBookSeconds("a.txt", 300), StatsBookSeconds("b.epub", 300)),
                dayBooks = listOf(ReadingBackupDayBook(today, "a.txt", 600, 5)),
                lastPercent = listOf(StatsLastPercent("a.txt", 5)),
            ),
            bookmarks = BookmarksBackup(
                listOf(BookmarkBookBackup(aIdentity, listOf(Bookmark(1, 20, 10, "标题", "摘录", 123L)))),
            ),
            progress = ProgressBackup(
                books = listOf(ProgressBookBackup(aIdentity, ReadingBackupProgress(1, 20, 10, "第二章", now - 1000))),
                lastBookName = "a.txt",
                lastBookProgress = ReadingBackupProgress(1, 20, 10, "第二章", now - 1000),
                readingActive = false,
            ),
            settings = SettingsBackup(settings.backupValues(prefs).map { (k, v) ->
                when (v) {
                    is Int -> SettingBackupEntry(k, "int", v)
                    is Boolean -> SettingBackupEntry(k, "bool", v)
                    else -> SettingBackupEntry(k, "string", v.toString())
                }
            }),
            books = listOf(a, b),
        )
    }

    private fun environment(): Env {
        val readerFake = FakeSharedPreferences(baseValues())
        val shelfFake = FakeSharedPreferences(mapOf("library_view_custom_order" to """["local.txt"]"""))
        val access = PreferenceFiles.of(readerFake)
        val shelfAccess = PreferenceFiles.of(shelfFake)
        val stores = ReaderStores.withAccess(access)
        val inventory = TestInventory(targetBooks)
        val journalDir = File(root, "restore-journal")
        val transaction = FullBackupTransaction(
            reader = SharedPreferencesReadingStore(access),
            shelfView = SharedPreferencesReadingStore(shelfAccess),
            files = inventory,
            stores = stores,
            shelfPreferences = ShelfPreferences(shelfAccess),
            journalStore = RestoreJournalStore(journalDir),
        )
        return Env(readerFake, shelfFake, stores, inventory, transaction, shelfAccess, journalDir)
    }

    private fun baseValues(): Map<String, Any?> = mapOf(
        ReadingPreferenceKeys.FONT_SIZE to 12,
        ReadingPreferenceKeys.LINE_SPACING to 150,
        ReadingPreferenceKeys.THEME to 1,
        ReadingPreferenceKeys.DPI to 280,
        ReadingPreferenceKeys.FONT_FACE to 0,
        ReadingPreferenceKeys.CLEAN_TEXT to false,
        ReadingPreferenceKeys.BRIGHTNESS to 50,
        ReadingPreferenceKeys.TAP_TO_PAGE to false,
        ReadingPreferenceKeys.HAPTICS to false,
        ReadingPreferenceKeys.HAPTIC_STRENGTH to 30,
        ReadingPreferenceKeys.AUTO_SPEED to 60,
        ReadingPreferenceKeys.CROWN_SENSITIVITY to 30,
        ReadingPreferenceKeys.CROWN_REVERSED to true,
        ReadingPreferenceKeys.TOUCH_SENSITIVITY to 60,
        ReadingPreferenceKeys.TXT_CHAPTER_LIMIT to 7000,
        ReadingPreferenceKeys.TOTAL_SECONDS to 111,
        "${ReadingPreferenceKeys.DAY_PREFIX}$today" to 111,
        "${ReadingPreferenceKeys.BOOK_SECONDS_PREFIX}local.txt" to 111,
        "${ReadingPreferenceKeys.BOOKMARK_PREFIX}local.txt" to
            """[{"ch":0,"of":1,"pc":1,"ti":"本地","sn":"本地","at":1}]""",
        "${ReadingPreferenceKeys.CHAPTER_PREFIX}local.txt" to 2,
        "${ReadingPreferenceKeys.OFFSET_PREFIX}local.txt" to 3,
        "${ReadingPreferenceKeys.PERCENT_PREFIX}local.txt" to 4,
        "${ReadingPreferenceKeys.TITLE_PREFIX}local.txt" to "本地章",
        "${ReadingPreferenceKeys.LAST_READ_PREFIX}local.txt" to 1000L,
        ReadingPreferenceKeys.LAST_BOOK to "local.txt",
        ReadingPreferenceKeys.READING_ACTIVE to false,
        "${ReadingPreferenceKeys.PINNED_PREFIX}local.txt" to true,
        ReadingPreferenceKeys.COLLECTIONS to """[{"name":"本地","books":["local.txt"]}]""",
        ReadingPreferenceKeys.AUTO_IGNORE to """["local.txt"]""",
    )

    private data class Env(
        val readerFake: FakeSharedPreferences,
        val shelfFake: FakeSharedPreferences,
        val stores: ReaderStores,
        val inventory: TestInventory,
        val transaction: FullBackupTransaction,
        val shelfAccess: com.dsh.watchreader.data.preferences.PreferenceAccess,
        val journalDir: File,
    )

    private fun prepareArchive() {
        archive = File(root, "backup.zip")
        FullBackupExporter.export(sourceSnapshot(), archive, "9.2.0", now = now)
        parsed = FullBackupValidator.inspect(archive, now)
    }

    private fun restore(env: Env, category: BackupCategory): FullRestoreResult {
        val plan = FullBackupImporter.plan(parsed, BackupSelection.of(category), env.inventory)
        return env.transaction.execute(parsed, plan)
    }

    private fun copySourceBooks() {
        aFile.copyTo(File(targetBooks, "a.txt"), overwrite = true)
        bFile.copyTo(File(targetBooks, "b.epub"), overwrite = true)
    }

    @Test
    fun snapshotFromReaderPrefsMapsAllFiveCategories() {
        val source = sourceSnapshot()
        val readerFake = FakeSharedPreferences(source.readerPrefs)
        val shelfFake = FakeSharedPreferences(source.shelfViewPrefs)
        val access = PreferenceFiles.of(readerFake)
        val shelfAccess = PreferenceFiles.of(shelfFake)
        val stores = ReaderStores.withAccess(access)
        val coordinator = BackupSnapshotCoordinator(
            SharedPreferencesReadingStore(access),
            SharedPreferencesReadingStore(shelfAccess),
            TestInventory(sourceBooks),
            stores.settings,
        )
        val snapshot = coordinator.snapshot(BackupSelection.all(), now)
        assertEquals(2, snapshot.books.size)
        assertEquals(600, snapshot.stats!!.totalSeconds)
        assertEquals(2, snapshot.stats!!.books.size)
        assertEquals(1, snapshot.bookmarks!!.bookmarkCount)
        assertEquals(1, snapshot.progress!!.progressCount)
        assertEquals("a.txt", snapshot.progress!!.lastBookName)
        assertEquals(18, snapshot.settings!!.count)
        assertEquals(listOf("b.epub", "a.txt"), snapshot.shelf!!.order)
        assertEquals(true, snapshot.shelf!!.books.first { it.identity.name == "a.txt" }.pinned)
    }

    @Test
    fun allFiveCategoriesRestoreTogether() {
        prepareArchive()
        val env = environment()
        val plan = FullBackupImporter.plan(parsed, BackupSelection.all(), env.inventory)
        val result = env.transaction.execute(parsed, plan)
        assertTrue(result.message, result.ok)
        assertEquals(0, result.pendingBookmarks)
        assertEquals(0, result.pendingProgress)
        assertTrue(File(targetBooks, "a.txt").exists())
        assertTrue(File(targetBooks, "b.epub").exists())
        assertEquals(600, env.readerFake.getInt("sec_total", 0))
        assertEquals(18, env.readerFake.getInt("font", 0))
        assertEquals(6000, env.readerFake.getInt(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT, 0))
        assertTrue(env.readerFake.contains("bm:a.txt"))
        assertEquals(1, env.readerFake.getInt("ch:a.txt", 0))
        assertTrue(env.readerFake.getBoolean("pin:a.txt", false))
    }

    @Test
    fun rollbackFailureIsReported() {
        prepareArchive()
        copySourceBooks()
        val env = environment()
        env.readerFake.failAllCommits = true
        val plan = FullBackupImporter.plan(parsed, BackupSelection.of(BackupCategory.READING_STATS), env.inventory)
        val result = env.transaction.execute(parsed, plan)
        assertFalse(result.ok)
        assertTrue(result.rollbackFailed)
        assertTrue(result.message.contains("回滚"))
        val pending = RestoreJournalStore(env.journalDir).loadAll().single().journal
        assertEquals(RestorePhase.FAILED_RECOVERY_REQUIRED, pending!!.phase)
    }

    @Test
    fun snapshotOnlyWritesSelectedCategory() {
        val source = sourceSnapshot()
        val access = PreferenceFiles.of(FakeSharedPreferences(source.readerPrefs))
        val shelfAccess = PreferenceFiles.of(FakeSharedPreferences(source.shelfViewPrefs))
        val stores = ReaderStores.withAccess(access)
        val coordinator = BackupSnapshotCoordinator(
            SharedPreferencesReadingStore(access),
            SharedPreferencesReadingStore(shelfAccess),
            TestInventory(sourceBooks),
            stores.settings,
        )
        val snapshot = coordinator.snapshot(BackupSelection.of(BackupCategory.SETTINGS), now)
        assertEquals(0, snapshot.books.size)
        assertTrue(snapshot.shelf == null)
        assertTrue(snapshot.stats == null)
        assertTrue(snapshot.bookmarks == null)
        assertTrue(snapshot.progress == null)
        assertEquals(18, snapshot.settings!!.count)
    }

    @Test
    fun emptySnapshotSelectionIsRejected() {
        val readerFake = FakeSharedPreferences()
        val access = PreferenceFiles.of(readerFake)
        val stores = ReaderStores.withAccess(access)
        val coordinator = BackupSnapshotCoordinator(
            SharedPreferencesReadingStore(access),
            SharedPreferencesReadingStore(PreferenceFiles.of(FakeSharedPreferences())),
            TestInventory(sourceBooks),
            stores.settings,
        )
        assertThrows(ReadingBackupException::class.java) {
            coordinator.snapshot(BackupSelection.none(), now)
        }
    }

    @Test
    fun failedPreferenceWriteAfterBookRestoreDeletesNewBooks() {
        prepareArchive()
        val env = environment()
        env.readerFake.throwNextCommit = true
        val plan = FullBackupImporter.plan(
            parsed,
            BackupSelection.of(BackupCategory.BOOKS, BackupCategory.READING_STATS),
            env.inventory,
        )
        val result = env.transaction.execute(parsed, plan)
        assertFalse(result.ok)
        assertFalse(result.rollbackFailed)
        assertFalse(File(targetBooks, "a.txt").exists())
        assertFalse(File(targetBooks, "b.epub").exists())
        assertEquals(111, env.readerFake.getInt("sec_total", 0))
    }

    @Test
    fun bookmarksAndProgressForBooksRestoredInSameTransactionAreApplied() {
        prepareArchive()
        val env = environment()
        val plan = FullBackupImporter.plan(
            parsed,
            BackupSelection.of(BackupCategory.BOOKS, BackupCategory.BOOKMARKS, BackupCategory.READING_PROGRESS),
            env.inventory,
        )
        val result = env.transaction.execute(parsed, plan)
        assertTrue(result.message, result.ok)
        assertTrue(File(targetBooks, "a.txt").exists())
        assertTrue(env.readerFake.contains("bm:a.txt"))
        assertEquals(1, env.readerFake.getInt("ch:a.txt", 0))
        assertEquals(0, result.pendingBookmarks)
        assertEquals(0, result.pendingProgress)
    }

    @Test
    fun onlySettingsChangesWhenRestoringSettings() {
        prepareArchive()
        copySourceBooks()
        val env = environment()
        val result = restore(env, BackupCategory.SETTINGS)
        assertTrue(result.message, result.ok)
        assertEquals(18, env.readerFake.getInt("font", 0))
        assertEquals(6000, env.readerFake.getInt(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT, 0))
        assertEquals(111, env.readerFake.getInt("sec_total", 0))
        assertNotNull(env.readerFake.getString("bm:local.txt", null))
        assertEquals(2, env.readerFake.getInt("ch:local.txt", 0))
        assertTrue(env.readerFake.getBoolean("pin:local.txt", false))
    }

    @Test
    fun onlyStatisticsChangesWhenRestoringStats() {
        prepareArchive()
        copySourceBooks()
        val env = environment()
        val result = restore(env, BackupCategory.READING_STATS)
        assertTrue(result.message, result.ok)
        assertEquals(600, env.readerFake.getInt("sec_total", 0))
        assertEquals(12, env.readerFake.getInt("font", 0))
        assertNotNull(env.readerFake.getString("bm:local.txt", null))
        assertEquals(2, env.readerFake.getInt("ch:local.txt", 0))
        assertTrue(env.readerFake.getBoolean("pin:local.txt", false))
    }

    @Test
    fun onlyBookmarksChangeWhenRestoringBookmarks() {
        prepareArchive()
        copySourceBooks()
        val env = environment()
        val result = restore(env, BackupCategory.BOOKMARKS)
        assertTrue(result.message, result.ok)
        assertTrue(env.readerFake.contains("bm:a.txt"))
        assertFalse(env.readerFake.contains("bm:local.txt"))
        assertEquals(111, env.readerFake.getInt("sec_total", 0))
        assertEquals(12, env.readerFake.getInt("font", 0))
        assertEquals(2, env.readerFake.getInt("ch:local.txt", 0))
    }

    @Test
    fun onlyProgressChangesWhenRestoringProgress() {
        prepareArchive()
        copySourceBooks()
        val env = environment()
        val result = restore(env, BackupCategory.READING_PROGRESS)
        assertTrue(result.message, result.ok)
        assertEquals(1, env.readerFake.getInt("ch:a.txt", 0))
        assertEquals("a.txt", env.readerFake.getString("lastbook", null))
        assertEquals(111, env.readerFake.getInt("sec_total", 0))
        assertEquals(12, env.readerFake.getInt("font", 0))
        assertNotNull(env.readerFake.getString("bm:local.txt", null))
    }

    @Test
    fun onlyBooksChangeWhenRestoringShelf() {
        prepareArchive()
        val env = environment()
        File(targetBooks, "local.txt").writeText("local")
        val result = restore(env, BackupCategory.BOOKS)
        assertTrue(result.message, result.ok)
        assertEquals(aText, File(targetBooks, "a.txt").readText())
        assertEquals("B content", File(targetBooks, "b.epub").readText())
        assertTrue(File(targetBooks, "local.txt").exists())
        assertTrue(env.readerFake.getBoolean("pin:a.txt", false))
        assertFalse(env.readerFake.getBoolean("pin:local.txt", false))
        assertEquals(111, env.readerFake.getInt("sec_total", 0))
        assertEquals(12, env.readerFake.getInt("font", 0))
        assertNotNull(env.readerFake.getString("bm:local.txt", null))
        assertEquals(2, env.readerFake.getInt("ch:local.txt", 0))
        assertEquals(listOf("b.epub", "a.txt"), ShelfPreferences(env.shelfAccess).order)
    }

    @Test
    fun twoCategoryRestoreLeavesOthersUntouched() {
        prepareArchive()
        copySourceBooks()
        val env = environment()
        val plan = FullBackupImporter.plan(
            parsed,
            BackupSelection.of(BackupCategory.SETTINGS, BackupCategory.BOOKMARKS),
            env.inventory,
        )
        val result = env.transaction.execute(parsed, plan)
        assertTrue(result.message, result.ok)
        assertEquals(18, env.readerFake.getInt("font", 0))
        assertEquals(6000, env.readerFake.getInt(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT, 0))
        assertTrue(env.readerFake.contains("bm:a.txt"))
        assertEquals(111, env.readerFake.getInt("sec_total", 0))
        assertEquals(2, env.readerFake.getInt("ch:local.txt", 0))
        assertTrue(env.readerFake.getBoolean("pin:local.txt", false))
    }

    @Test
    fun sameNameDifferentContentIsNeverOverwritten() {
        prepareArchive()
        File(targetBooks, "a.txt").writeText("different local content")
        val env = environment()
        val plan = FullBackupImporter.plan(parsed, BackupSelection.of(BackupCategory.BOOKS), env.inventory)
        assertEquals(BookRestoreAction.CONFLICT, plan.shelfPlan!!.items.first { it.name == "a.txt" }.action)
        val result = env.transaction.execute(parsed, plan)
        assertTrue(result.message, result.ok)
        assertEquals("different local content", File(targetBooks, "a.txt").readText())
        assertEquals("B content", File(targetBooks, "b.epub").readText())
        assertTrue(result.partial)
        assertTrue(result.skippedConflicts >= 1)
    }

    @Test
    fun commitFailureRollsBackReaderData() {
        prepareArchive()
        copySourceBooks()
        val env = environment()
        env.readerFake.throwNextCommit = true
        val plan = FullBackupImporter.plan(parsed, BackupSelection.of(BackupCategory.READING_STATS), env.inventory)
        val result = env.transaction.execute(parsed, plan)
        assertFalse(result.ok)
        assertFalse(result.rollbackFailed)
        assertEquals(111, env.readerFake.getInt("sec_total", 0))
        assertEquals(12, env.readerFake.getInt("font", 0))
        assertEquals(2, env.readerFake.getInt("ch:local.txt", 0))
    }

    @Test
    fun missingCategoryCannotBeRestored() {
        prepareArchive()
        val withoutSettings = parsed.copy(
            manifest = parsed.manifest.copy(categories = parsed.manifest.categories - BackupCategory.SETTINGS),
            settings = null,
        )
        assertThrows(ReadingBackupException::class.java) {
            FullBackupImporter.plan(
                withoutSettings,
                BackupSelection.of(BackupCategory.SETTINGS),
                TestInventory(targetBooks),
            )
        }
    }

    @Test
    fun successfulRestoreLeavesNoJournal() {
        prepareArchive()
        val env = environment()
        val plan = FullBackupImporter.plan(parsed, BackupSelection.of(BackupCategory.SETTINGS), env.inventory)
        val result = env.transaction.execute(parsed, plan)
        assertTrue(result.message, result.ok)
        assertTrue(env.journalDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun resultCountsUseEffectivePlanAfterConflict() {
        prepareArchive()
        File(targetBooks, "a.txt").writeText("different local content")
        val env = environment()
        val plan = FullBackupImporter.plan(parsed, BackupSelection.all(), env.inventory)
        val result = env.transaction.execute(parsed, plan)
        assertTrue(result.message, result.ok)
        assertEquals(1, result.counts[BackupCategory.BOOKS])
        assertEquals(1, result.restoredBooks)
        assertTrue(result.skippedConflicts >= 1)
        assertTrue(result.partial)
    }

    private class TestInventory(private val directory: File) : BookFileAccess, LocalBookInventory {
        override fun bookDirectory(): File = directory
        override fun find(name: String): LocalBookState? {
            val file = File(directory, name)
            if (!file.isFile) return null
            return LocalBookState(name, bookFormatOf(name), file.length(), BookDigest.sha256(file), null)
        }

        override fun bookFile(name: String): File? = File(directory, name).takeIf { it.isFile }
        override fun chapterCount(name: String): Int? = if (File(directory, name).isFile) 3 else null
        override fun chapterLength(name: String, chapter: Int): Int? = if (chapter in 0..2) 1000 else null
        override fun bookFiles(): List<File> = directory.listFiles().orEmpty().filter { it.isFile }
        override fun publish(temp: File, target: File, overwrite: Boolean): BookPublishResult =
            if (!overwrite && target.exists()) BookPublishResult.Conflict
            else if (temp.renameTo(target)) BookPublishResult.Saved
            else BookPublishResult.Failed
        override fun publishUnique(temp: File, directory: File, preferred: File, keepBoth: Boolean): BookPublishResult =
            publish(temp, preferred, overwrite = false)
        override fun delete(target: File): Boolean = target.delete()
        override fun exists(target: File): Boolean = target.isFile
        override fun size(target: File): Long = if (target.isFile) target.length() else 0L
    }
}
