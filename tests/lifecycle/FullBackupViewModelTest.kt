package com.dsh.watchreader.viewmodel

import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import android.net.Uri
import com.dsh.watchreader.backup.AnyRestorePreparation
import com.dsh.watchreader.backup.BackupCategory
import com.dsh.watchreader.backup.BackupContentPreview
import com.dsh.watchreader.backup.BackupManifestFile
import com.dsh.watchreader.backup.BackupProgressListener
import com.dsh.watchreader.backup.BackupSelection
import com.dsh.watchreader.backup.FullBackupExportResult
import com.dsh.watchreader.backup.FullBackupManifest
import com.dsh.watchreader.backup.FullRestorePreparation
import com.dsh.watchreader.backup.FullRestorePreview
import com.dsh.watchreader.backup.FullRestoreResult
import com.dsh.watchreader.backup.LinkBackupService
import com.dsh.watchreader.backup.ParsedFullBackup
import com.dsh.watchreader.backup.RestoreRecoveryResult
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.backup.ReadingBackupStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FullBackupViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeFullBackup : ReadingBackupStore, LinkBackupService {
        var previewSelections = mutableListOf<BackupSelection>()
        var exported: BackupSelection? = null
        var linked: BackupSelection? = null
        var applied: BackupSelection? = null
        val archive: File = File.createTempFile("vm-backup-", ".zip").apply { writeText("zip") }

        override fun exportToDownload(): String = "old.json"
        override fun exportJson(): String = "{}"
        override fun exportCsv(): String = ""
        override fun previewCurrent(): ReadingBackupPreview = legacyPreview()
        override fun prepareRestore(uri: Uri): ReadingRestorePreparation =
            ReadingRestorePreparation(legacyBackup(), legacyPreview())
        override fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult =
            ReadingRestoreResult(true, "旧版已恢复")
        override fun restoreText(json: String?): ReadingRestoreResult = ReadingRestoreResult(true, "ok")

        override fun suggestedBackupName(selection: BackupSelection): String = "SummerRead-Backup.zip"

        override fun previewBackup(
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): BackupContentPreview {
            previewSelections.add(selection)
            return contentPreview(selection)
        }

        override fun exportBackup(
            uri: Uri,
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): FullBackupExportResult {
            exported = selection
            return FullBackupExportResult(true, "备份成功", "a.zip", 1L, 2L, 1, mapOf(BackupCategory.BOOKS to 1), "a.zip")
        }

        override fun exportBackupToDownloads(
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): FullBackupExportResult {
            exported = selection
            return FullBackupExportResult(true, "已保存", "a.zip", 1L, 2L, 1, emptyMap(), "Download/a.zip")
        }

        override fun exportBackupForLink(
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): FullBackupExportResult {
            linked = selection
            return FullBackupExportResult(
                ok = true,
                message = "备份成功",
                fileName = archive.name,
                createdAt = 1L,
                sizeBytes = 2L,
                bookCount = 1,
                counts = mapOf(BackupCategory.BOOKS to 1),
                location = "Summer Link 待发送",
                filePath = archive.absolutePath,
            )
        }

        override fun prepareAnyRestore(
            uri: Uri,
            onProgress: BackupProgressListener?,
        ): AnyRestorePreparation = AnyRestorePreparation.Full(
            FullRestorePreparation(parsed(), "a.zip", restorePreview()),
        )

        override fun applyFullRestore(
            preparation: FullRestorePreparation,
            selection: BackupSelection,
            onProgress: BackupProgressListener?,
        ): FullRestoreResult {
            applied = selection
            return FullRestoreResult(
                ok = true,
                message = "恢复完成",
                categories = selection.ordered(),
                counts = mapOf(BackupCategory.BOOKS to 1),
                restoredBooks = 1,
            )
        }

        override fun discardFullRestore(preparation: FullRestorePreparation) {
            preparation.close()
        }

        override fun fullBackupCategories(): List<BackupCategory> = BackupCategory.entries

        override fun recoverPendingRestore(): RestoreRecoveryResult =
            RestoreRecoveryResult(false, true, "没有未完成事务")

        private fun parsed(): ParsedFullBackup {
            val manifest = FullBackupManifest(
                1, "backup-1", System.currentTimeMillis() - 1000, "", "Asia/Shanghai",
                "9.2.0", "android", BackupCategory.entries,
                BackupCategory.entries.associateWith { 1 },
                emptyList<BackupManifestFile>(), 0,
            )
            return ParsedFullBackup(archive, manifest, null, null, null, null, null, emptyMap())
        }

        private fun contentPreview(selection: BackupSelection) = BackupContentPreview(
            selection, System.currentTimeMillis(), selection.ordered(),
            selection.ordered().associateWith { 2 }, 3, 1024L, 20L,
        )

        private fun restorePreview() = FullRestorePreview(
            fileName = "a.zip",
            createdAt = System.currentTimeMillis() - 1000,
            appVersion = "9.2.0",
            formatVersion = 1,
            availableCategories = BackupCategory.entries,
            selectedCategories = BackupCategory.entries,
            counts = BackupCategory.entries.associateWith { 1 },
            bookCount = 1,
            matchedBooks = 1,
            missingBooks = 0,
            conflictBooks = 0,
            bookmarkCount = 1,
            progressCount = 1,
            readingRecordCount = 1,
            settingCount = 14,
            pendingBookmarks = 0,
            pendingProgress = 0,
            warnings = emptyList(),
        )

        private fun legacyPreview() = ReadingBackupPreview(
            format = 2, backupId = "id", exportedAt = 1, totalSeconds = 1,
            dayCount = 1, bookCount = 1, progressCount = 1, lastBookName = null,
        )

        private fun legacyBackup() = com.dsh.watchreader.backup.ReadingBackup(
            format = 2, backupId = "id", exportedAt = 1, exportedAtText = null,
            timeZone = null, totalSeconds = 1, days = emptyList(), books = emptyList(),
            lastBook = null, pending = emptyList(),
        )
    }

    @Test
    fun selectionCanBeToggledAndEmptySelectionIsRejected() {
        val store = FakeFullBackup()
        val model = BackupViewModel(store)
        model.openSelection()
        assertEquals(BackupViewModel.Phase.SELECT, model.state.value.phase)
        assertEquals(BackupCategory.entries.toSet(), model.state.value.selection)
        model.clearSelection()
        model.reviewSelection()
        assertTrue(model.state.value.error)
        assertTrue(model.state.value.message.contains("至少"))
        model.selectAll()
        assertEquals(BackupCategory.entries.toSet(), model.state.value.selection)
    }

    @Test
    fun fullBackupPreviewAndExportUseSelectedCategories() {
        val store = FakeFullBackup()
        val model = BackupViewModel(store)
        model.openSelection()
        model.toggleCategory(BackupCategory.SETTINGS)
        model.toggleCategory(BackupCategory.BOOKMARKS)
        model.reviewSelection()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.REVIEW_BACKUP, model.state.value.phase)
        assertEquals(setOf(BackupCategory.BOOKS, BackupCategory.READING_STATS, BackupCategory.READING_PROGRESS),
            store.previewSelections.single().categories)
        model.exportSelectedToDownloads()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.DONE, model.state.value.phase)
        assertEquals(setOf(BackupCategory.BOOKS, BackupCategory.READING_STATS, BackupCategory.READING_PROGRESS),
            store.exported!!.categories)
    }

    @Test
    fun linkSelectionFlowPreviewsAndSendsOnlyChosenCategories() {
        val store = FakeFullBackup()
        val sent = mutableListOf<File>()
        val model = BackupViewModel(store) { sent += it }
        model.openLinkSelection()
        assertEquals(BackupViewModel.Phase.SELECT, model.state.value.phase)
        assertTrue(model.state.value.linkTarget)
        model.toggleCategory(BackupCategory.BOOKS)
        model.toggleCategory(BackupCategory.BOOKMARKS)
        val chosen = setOf(
            BackupCategory.READING_STATS, BackupCategory.READING_PROGRESS, BackupCategory.SETTINGS,
        )
        model.reviewSelection()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.REVIEW_BACKUP, model.state.value.phase)
        assertEquals(chosen, store.previewSelections.last().categories)
        assertTrue(model.state.value.linkTarget)
        model.exportSelectedForLink()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.DONE, model.state.value.phase)
        assertTrue(model.state.value.linkQueued)
        assertEquals(chosen, store.linked?.categories)
        assertEquals(listOf(store.archive), sent)
    }

    @Test
    fun linkSelectionWithoutReadingStatsIsStillSentAndExplained() {
        val store = FakeFullBackup()
        val model = BackupViewModel(store) { }
        model.openLinkSelection()
        model.clearSelection()
        model.toggleCategory(BackupCategory.READING_PROGRESS)
        model.reviewSelection()
        waitUntil { !model.state.value.busy }
        model.exportSelectedForLink()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.DONE, model.state.value.phase)
        assertEquals(setOf(BackupCategory.READING_PROGRESS), store.linked?.categories)
        assertTrue(model.state.value.details.any { it.contains("未包含阅读时长") })
    }

    @Test
    fun exportAllForLinkQueuesOneFullBackupAndReportsQueued() {
        val store = FakeFullBackup()
        val sent = mutableListOf<File>()
        val model = BackupViewModel(store) { sent += it }
        model.exportAllForLink()
        waitUntil { !model.state.value.busy }
        assertEquals(BackupViewModel.Phase.DONE, model.state.value.phase)
        assertTrue(model.state.value.linkQueued)
        assertEquals(setOf(BackupCategory.BOOKS, BackupCategory.READING_STATS,
            BackupCategory.BOOKMARKS, BackupCategory.READING_PROGRESS, BackupCategory.SETTINGS),
            store.linked?.categories)
        assertEquals(listOf(store.archive), sent)
    }

    private fun waitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5000
        while (!predicate() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue("condition timeout", predicate())
    }

    @Test
    fun selectedCategorySetIsIndependentOfBackupAvailability() {
        val all = BackupSelection.all()
        val onlyBookmarks = all.minus(BackupCategory.BOOKS).minus(BackupCategory.READING_STATS)
            .minus(BackupCategory.READING_PROGRESS).minus(BackupCategory.SETTINGS)
        assertEquals(setOf(BackupCategory.BOOKMARKS), onlyBookmarks.categories)
        assertFalse(onlyBookmarks.contains(BackupCategory.BOOKS))
        assertEquals(BackupCategory.entries.toSet(), all.categories)
    }
}
