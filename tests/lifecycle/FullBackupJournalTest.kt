package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.contracts.BookPublishResult

import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PreferenceFiles
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FullBackupJournalTest {
    private val root = Files.createTempDirectory("restore-journal-test").toFile()
    private val booksDir = File(root, "books").apply { mkdirs() }
    private val journalDir = File(root, "journal")
    private val readerFake = FakeSharedPreferences(
        mapOf(
            "font" to 12,
            "sec_total" to 111,
            "reading_tags" to setOf("a", "b"),
            "last_read" to 123456789L,
            "brightness" to 0.5f,
        ),
    )
    private val shelfFake = FakeSharedPreferences(mapOf("library_view_custom_order" to """["local.txt"]"""))
    private val readerAccess = PreferenceFiles.of(readerFake)
    private val shelfAccess = PreferenceFiles.of(shelfFake)
    private val reader = SharedPreferencesReadingStore(readerAccess)
    private val shelfView = SharedPreferencesReadingStore(shelfAccess)
    private val store = RestoreJournalStore(journalDir)
    private val inventory = object : BookFileAccess {
        override fun bookDirectory(): File = booksDir
        override fun bookFile(name: String): File? = File(booksDir, name).takeIf { it.isFile }
        override fun bookFiles(): List<File> = booksDir.listFiles().orEmpty().filter { it.isFile }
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

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun journal(book: RestoreJournalBook? = null): RestoreJournal =
        store.begin(
            backupId = "backup-1",
            selection = BackupSelection.all(),
            readerSnapshot = reader.snapshot(),
            shelfSnapshot = shelfView.snapshot(),
            plannedBooks = listOfNotNull(book),
        )

    private fun book(name: String, content: String): RestoreJournalBook {
        File(booksDir, name).writeText(content)
        return RestoreJournalBook(
            name = name,
            sha256 = BookDigest.sha256(File(booksDir, name)),
            sizeBytes = File(booksDir, name).length(),
            published = true,
        )
    }

    private fun writeReader(values: Map<String, Any?>) {
        assertTrue(reader.commit(reader.snapshot().keys, values))
    }

    @Test
    fun snapshotCodecPreservesSupportedTypesAndNull() {
        val source = mapOf<String, Any?>(
            "string" to "值",
            "int" to 7,
            "long" to 9_000_000_000L,
            "float" to 1.25f,
            "bool" to true,
            "set" to setOf("x", "y"),
            "null" to null,
        )
        val decoded = ReadingSnapshotCodec.decode(ReadingSnapshotCodec.encode(source))
        assertEquals(source, decoded)
    }

    @Test
    fun journalRoundTripPersistsPhaseAndSnapshotLocation() {
        val createdBook = RestoreJournalBook("a.txt", "a".repeat(64), 10)
        val started = journal(createdBook)
        assertEquals(RestorePhase.SNAPSHOTTED, started.phase)
        val loaded = store.loadAll().single().journal
        assertNotNull(loaded)
        assertEquals(started.transactionId, loaded!!.transactionId)
        assertEquals(RestoreJournalFormat.VERSION, loaded.version)
        assertEquals(createdBook, loaded.books.single())
        assertEquals(reader.snapshot(), store.readSnapshot(loaded, reader = true))

        val next = store.update(loaded.copy(phase = RestorePhase.RESTORING_BOOKS, lastError = "测试"))
        val reloaded = store.loadAll().single().journal!!
        assertEquals(RestorePhase.RESTORING_BOOKS, reloaded.phase)
        assertEquals("测试", reloaded.lastError)
        assertEquals(next.transactionId, reloaded.transactionId)
    }

    @Test
    fun preparingJournalOnlyCleansTemporaryFiles() {
        var started = journal()
        val temp = File(booksDir, ".summer-restore-test.tmp").apply { writeText("tmp") }
        started = store.update(
            started.copy(
                phase = RestorePhase.PREPARING,
                tempFiles = listOf(temp.name),
            ),
        )
        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.message, result.success)
        assertFalse(temp.exists())
        assertEquals(111, readerFake.getInt("sec_total", 0))
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun restoringDataWithMatchingBookRollsBackPreferencesAndDeletesAddedBook() {
        var started = journal(RestoreJournalBook("a.txt", "a".repeat(64), 1))
        val added = book("a.txt", "new book")
        started = store.update(started.copy(phase = RestorePhase.RESTORING_DATA, books = listOf(added)))
        writeReader(mapOf("font" to 18, "sec_total" to 600, "reading_tags" to setOf("new")))

        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.message, result.success)
        assertEquals(12, readerFake.getInt("font", 0))
        assertEquals(111, readerFake.getInt("sec_total", 0))
        assertEquals(setOf("a", "b"), readerFake.getStringSet("reading_tags", mutableSetOf()))
        assertFalse(File(booksDir, "a.txt").exists())
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun rollbackDoesNotDeleteUnrelatedFileWithSameName() {
        val expected = RestoreJournalBook("a.txt", "a".repeat(64), 5)
        var started = journal(expected)
        // 计划和日志认为要新增 a.txt，但恢复中途被另一个同名不同内容文件占用。
        File(booksDir, "a.txt").writeText("local content")
        started = store.update(started.copy(phase = RestorePhase.RESTORING_DATA))
        writeReader(mapOf("font" to 99))

        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.message, result.success)
        assertEquals(12, readerFake.getInt("font", 0))
        assertEquals("local content", File(booksDir, "a.txt").readText())
    }

    @Test
    fun rollbackIsIdempotentWhenRunAgain() {
        var started = journal(RestoreJournalBook("a.txt", "a".repeat(64), 3))
        started = store.update(started.copy(phase = RestorePhase.RESTORING_DATA, books = listOf(book("a.txt", "abc"))))
        writeReader(mapOf("font" to 18))

        val first = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(first.message, first.success)
        val second = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(second.success)
        assertEquals(12, readerFake.getInt("font", 0))
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun verifyingInterruptedRollsBackInsteadOfCommittingUnverified() {
        var started = journal()
        writeReader(mapOf("font" to 18, "sec_total" to 600))
        started = store.update(
            started.copy(
                phase = RestorePhase.VERIFYING,
                expectedReaderDigest = store.digest(reader.snapshot()),
                expectedShelfDigest = store.digest(shelfView.snapshot()),
            ),
        )
        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.message, result.success)
        assertEquals(12, readerFake.getInt("font", 0))
        assertEquals(111, readerFake.getInt("sec_total", 0))
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun committingWithMatchingDigestsCompletesCommit() {
        var started = journal()
        writeReader(mapOf("font" to 18, "sec_total" to 600))
        started = store.update(
            started.copy(
                phase = RestorePhase.COMMITTING,
                expectedReaderDigest = store.digest(reader.snapshot()),
                expectedShelfDigest = store.digest(shelfView.snapshot()),
            ),
        )
        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.message, result.success)
        assertEquals(18, readerFake.getInt("font", 0))
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun verifyingWithChangedDataRollsBack() {
        var started = journal()
        writeReader(mapOf("font" to 18, "sec_total" to 600))
        started = store.update(
            started.copy(
                phase = RestorePhase.VERIFYING,
                expectedReaderDigest = store.digest(reader.snapshot()),
                expectedShelfDigest = store.digest(shelfView.snapshot()),
            ),
        )
        writeReader(mapOf("font" to 19, "sec_total" to 600))
        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.message, result.success)
        assertEquals(12, readerFake.getInt("font", 0))
        assertEquals(111, readerFake.getInt("sec_total", 0))
    }

    @Test
    fun committingWithMissingPublishedBookRollsBack() {
        var started = journal(RestoreJournalBook("a.txt", "a".repeat(64), 1))
        writeReader(mapOf("font" to 18, "sec_total" to 600))
        started = store.update(
            started.copy(
                phase = RestorePhase.COMMITTING,
                books = listOf(RestoreJournalBook("a.txt", "a".repeat(64), 1, published = true)),
                expectedReaderDigest = store.digest(reader.snapshot()),
                expectedShelfDigest = store.digest(shelfView.snapshot()),
            ),
        )
        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.message, result.success)
        assertEquals(12, readerFake.getInt("font", 0))
    }

    @Test
    fun corruptJournalKeepsDirectoryAndNeedsAttention() {
        val directory = File(journalDir, UUID.randomUUID().toString()).apply { mkdirs() }
        File(directory, RestoreJournalFormat.FILE_NAME).writeText("{broken")
        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.needsAttention)
        assertTrue(directory.isDirectory)
        assertEquals(12, readerFake.getInt("font", 0))
    }

    @Test
    fun failedRecoveryJournalIsPreserved() {
        var started = journal()
        started = store.markFailed(started, "回滚写入失败")
        val result = RestoreJournalRecovery.recover(store, reader, shelfView, inventory)
        assertTrue(result.needsAttention)
        assertTrue(store.loadAll().single().journal!!.phase == RestorePhase.FAILED_RECOVERY_REQUIRED)
    }

    @Test
    fun preflightRejectsInsufficientSpaceBeforeAnyWrite() {
        val check = RestorePreflight.check(
            bookDirectory = booksDir,
            journalDirectory = journalDir,
            bookBytes = 8L * 1024L * 1024L,
            snapshotBytes = 1024L * 1024L,
            probe = FixedProbe(usable = 1L * 1024L * 1024L, writable = true),
        )
        assertFalse(check.ok)
        assertTrue(check.message.contains("空间不足"))
        assertTrue(check.requiredBytes > check.availableBytes)
    }

    @Test
    fun preflightRejectsReadOnlyDirectories() {
        val check = RestorePreflight.check(
            bookDirectory = booksDir,
            journalDirectory = journalDir,
            bookBytes = 1,
            snapshotBytes = 1,
            probe = FixedProbe(usable = Long.MAX_VALUE, writable = false),
        )
        assertFalse(check.ok)
        assertTrue(check.message.contains("不可写"))
    }

    @Test
    fun preflightAcceptsEnoughSpaceAndWritableDirectories() {
        val check = RestorePreflight.check(
            bookDirectory = booksDir,
            journalDirectory = journalDir,
            bookBytes = 1024,
            snapshotBytes = 1024,
            probe = FixedProbe(usable = Long.MAX_VALUE, writable = true),
        )
        assertTrue(check.message, check.ok)
        assertTrue(journalDir.isDirectory)
    }

    private class FixedProbe(
        private val usable: Long,
        private val writable: Boolean,
    ) : RestoreStorageProbe {
        override fun usableBytes(directory: File): Long = usable
        override fun canWrite(directory: File): Boolean = writable
    }
}
