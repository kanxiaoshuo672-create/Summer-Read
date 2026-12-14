package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import android.net.Uri
import com.dsh.watchreader.backup.AnyRestorePreparation
import com.dsh.watchreader.backup.BackupCategory
import com.dsh.watchreader.backup.BackupContentPreview
import com.dsh.watchreader.backup.BackupProgress
import com.dsh.watchreader.backup.BackupProgressListener
import com.dsh.watchreader.backup.BackupSelection
import com.dsh.watchreader.backup.FullBackupExportResult
import com.dsh.watchreader.backup.FullBackupManifest
import com.dsh.watchreader.backup.FullRestorePreparation
import com.dsh.watchreader.backup.FullRestorePreview
import com.dsh.watchreader.backup.FullRestoreResult
import com.dsh.watchreader.backup.ParsedFullBackup
import com.dsh.watchreader.backup.RestoreRecoveryResult
import com.dsh.watchreader.backup.ReadingBackup
import com.dsh.watchreader.backup.ReadingBackupFormat
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.backup.ReadingBackupStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeBackup(
        var failExport: Boolean = false,
        var blockExport: Boolean = false,
    ) : ReadingBackupStore {
        @Volatile var exports = 0
        @Volatile var previews = 0
        @Volatile var restores = 0
        @Volatile var discards = 0
        val exportGate = CountDownLatch(1)

        override fun exportToDownload(): String {
            exports++
            if (blockExport) exportGate.await(5, TimeUnit.SECONDS)
            if (failExport) throw IllegalStateException("disk full")
            return "Download/SummerRead/a.json"
        }

        override fun exportJson(): String = "{}"
        override fun exportCsv(): String = ""
        override fun previewCurrent(): ReadingBackupPreview {
            previews++
            return preview()
        }

        override fun prepareRestore(uri: Uri): ReadingRestorePreparation =
            ReadingRestorePreparation(backup(), preview())

        override fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult {
            restores++
            return ReadingRestoreResult(true, "已恢复")
        }

        override fun restoreText(json: String?): ReadingRestoreResult = ReadingRestoreResult(true, "ok")

        override fun suggestedBackupName(selection: BackupSelection): String = "SummerRead-Backup.zip"

        override fun previewBackup(
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): BackupContentPreview = throw UnsupportedOperationException("legacy fake")

        override fun exportBackup(
            uri: Uri,
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): FullBackupExportResult = throw UnsupportedOperationException("legacy fake")

        override fun exportBackupToDownloads(
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): FullBackupExportResult = throw UnsupportedOperationException("legacy fake")

        override fun prepareAnyRestore(
            uri: Uri,
            onProgress: BackupProgressListener?,
        ): AnyRestorePreparation = throw UnsupportedOperationException("legacy fake")

        override fun applyFullRestore(
            preparation: FullRestorePreparation,
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): FullRestoreResult = throw UnsupportedOperationException("legacy fake")

        override fun discardFullRestore(preparation: FullRestorePreparation) {
            discards++
        }

        override fun fullBackupCategories(): List<BackupCategory> = BackupCategory.entries

        override fun recoverPendingRestore(): RestoreRecoveryResult =
            RestoreRecoveryResult(false, true, "没有未完成事务")

        private fun backup() = ReadingBackup(
            format = ReadingBackupFormat.CURRENT,
            backupId = "id",
            exportedAt = 1,
            exportedAtText = null,
            timeZone = null,
            totalSeconds = 0,
            days = emptyList(),
            books = emptyList(),
            lastBook = null,
            pending = emptyList(),
        )

        private fun preview() = ReadingBackupPreview(
            format = ReadingBackupFormat.CURRENT,
            backupId = "id",
            exportedAt = 1,
            totalSeconds = 0,
            dayCount = 0,
            bookCount = 0,
            progressCount = 0,
            lastBookName = null,
        )
    }

    private fun waitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!predicate() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue("condition was not reached before timeout", predicate())
    }

    private fun fullPreparation(file: File): FullRestorePreparation {
        val manifest = FullBackupManifest(
            formatVersion = 1,
            backupId = "id",
            createdAt = 1,
            createdAtText = "",
            timeZone = "UTC",
            appVersion = "",
            platform = "android",
            categories = emptyList(),
            counts = emptyMap(),
            files = emptyList(),
            bookBytes = 0,
        )
        val parsed = ParsedFullBackup(
            archive = file,
            manifest = manifest,
            shelf = null,
            stats = null,
            bookmarks = null,
            progress = null,
            settings = null,
            bookEntries = emptyMap(),
        )
        val preview = FullRestorePreview(
            fileName = "backup.zip",
            createdAt = 1,
            appVersion = "",
            formatVersion = 1,
            availableCategories = emptyList(),
            selectedCategories = emptyList(),
            counts = emptyMap(),
            bookCount = 0,
            matchedBooks = 0,
            missingBooks = 0,
            conflictBooks = 0,
            bookmarkCount = 0,
            progressCount = 0,
            readingRecordCount = 0,
            settingCount = 0,
            pendingBookmarks = 0,
            pendingProgress = 0,
            warnings = emptyList(),
        )
        return FullRestorePreparation(parsed, "backup.zip", preview)
    }

    @Test
    fun formatterFormatsBytesTimeAndProgress() {
        assertEquals("0 B", BackupResultFormatter.formatBytes(0))
        assertEquals("1.0 KB", BackupResultFormatter.formatBytes(1024))
        assertEquals("1.5 MB", BackupResultFormatter.formatBytes(1024 * 1024 + 512 * 1024))
        assertEquals("时间未知", BackupResultFormatter.formatTime(0))
        assertTrue(BackupResultFormatter.formatTime(1_700_000_000_000L).contains("-"))

        val label = BackupResultFormatter.progressLabel(
            BackupProgress(
                stage = "校验备份",
                done = 1,
                total = 2,
                bytesDone = 1024,
                bytesTotal = 2048,
                label = "data/x.json",
            ),
        )
        assertEquals("校验备份 1/2 · 1.0 KB/2.0 KB · data/x.json", label)
    }

    @Test
    fun legacyPreviewKeepsV1Wording() {
        val preview = ReadingBackupPreview(
            format = ReadingBackupFormat.LEGACY,
            backupId = null,
            exportedAt = 0,
            totalSeconds = 0,
            dayCount = 2,
            bookCount = 1,
            progressCount = 0,
            lastBookName = null,
        )

        val lines = BackupResultFormatter.legacyPreview(preview)
        assertEquals("旧版 v1 · 仅阅读时长 · 时间未知", lines.first())
        assertTrue(lines.any { it.contains("只恢复时长") })
    }

    @Test
    fun restoreFailureDetailDistinguishesRollbackFailure() {
        assertTrue(
            restoreFailureDetail(ReadingRestoreResult(false, "失败", rollbackFailed = true))
                .contains("回滚均未确认"),
        )
        assertTrue(
            restoreFailureDetail(ReadingRestoreResult(false, "失败"))
                .contains("已回滚"),
        )
    }

    @Test
    fun initialStateIsIdleAndNotBusy() {
        val model = BackupViewModel(FakeBackup())
        assertEquals(BackupViewModel.Phase.IDLE, model.state.value.phase)
        assertFalse(model.state.value.busy)
        assertFalse(model.state.value.error)
        assertTrue(model.state.value.message.isNotBlank())
    }

    @Test
    fun exportUpdatesStateToDone() = runBlocking {
        val backup = FakeBackup()
        val model = BackupViewModel(backup)
        model.export()
        assertTrue(model.state.value.busy)
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.DONE, model.state.value.phase)
        assertEquals(1, backup.exports)
    }

    @Test
    fun exportFailureUsesUnifiedErrorState() = runBlocking {
        val model = BackupViewModel(FakeBackup(failExport = true))
        model.export()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.ERROR, model.state.value.phase)
        assertTrue(model.state.value.error)
        assertTrue(model.state.value.message.contains("导出失败"))
    }

    @Test
    fun duplicateExportWhileBusyIsIgnored() = runBlocking {
        val backup = FakeBackup(blockExport = true)
        val model = BackupViewModel(backup)
        model.export()
        waitUntil { backup.exports == 1 }
        model.export()
        backup.exportGate.countDown()
        waitUntil { !model.state.value.busy }
        assertEquals(1, backup.exports)
        assertEquals(BackupViewModel.Phase.DONE, model.state.value.phase)
    }

    @Test
    fun canceledPreparationReleasesReservedRestore() = runBlocking {
        val backup = FakeBackup()
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val archive = File.createTempFile("prepared-", ".zip")
        val preparation = AnyRestorePreparation.Full(fullPreparation(archive))

        val owner = ReaderModelStore()
        val model = owner.model { BackupViewModel(backup) }
        model.restoreFromSource {
            started.countDown()
            gate.await(5, TimeUnit.SECONDS)
            preparation
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        owner.clear()
        gate.countDown()
        waitUntil { backup.discards == 1 }
        archive.delete()
        Unit
    }

    @Test
    fun previewUpdatesStateWithoutLeavingBusy() = runBlocking {
        val backup = FakeBackup()
        val model = BackupViewModel(backup)
        model.preview()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.PREVIEW, model.state.value.phase)
        assertEquals(1, backup.previews)
        assertFalse(model.state.value.error)
    }
}
