package com.dsh.watchreader.viewmodel

import android.net.Uri
import com.dsh.watchreader.backup.ReadingBackup
import com.dsh.watchreader.backup.ReadingBackupFormat
import com.dsh.watchreader.backup.ReadingBackupPreview
import com.dsh.watchreader.backup.ReadingRestorePreparation
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.repository.ReadingBackupStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
