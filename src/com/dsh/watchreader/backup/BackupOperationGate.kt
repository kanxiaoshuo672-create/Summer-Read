package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.reading.ReadingSessionRecovery
import com.dsh.watchreader.reading.ReadingSessionRegistry

/**
 * 备份/恢复任务的互斥与检查点。
 *
 * 所有导出、预览、恢复入口共享同一把锁、同一个“当前任务”标记和 restoreReserved。
 * 恢复事务日志的处理也集中在这里，保证任何入口在读写用户数据前都先结算遗留事务。
 */
internal class BackupOperationGate(
    private val journalStore: RestoreJournalStore,
    private val readerStore: ReadingKeyValueStore,
    private val shelfViewStore: ReadingKeyValueStore,
    private val files: BookFileAccess,
    private val statistics: ReadingStatisticsStore,
    private val sessions: ReadingSessionStore,
    private val onSettingsRestored: () -> Unit,
) {
    val lock = Any()

    private var operation: String? = null
    var restoreReserved: Boolean = false
        private set

    fun reserveRestore() {
        restoreReserved = true
    }

    fun releaseRestore() {
        restoreReserved = false
    }

    fun begin(label: String, allowReserved: Boolean = false) {
        if (operation != null) throw ReadingBackupException("已有备份或恢复任务正在进行，请稍候")
        if (restoreReserved && !allowReserved) {
            throw ReadingBackupException("已有恢复预览待确认，请先完成或取消该恢复")
        }
        operation = label
    }

    fun end() {
        operation = null
    }

    /** 启动时处理遗留事务；调用方必须已经持有 [lock]。 */
    fun recoverPendingLocked(): RestoreRecoveryResult {
        if (operation != null) {
            return RestoreRecoveryResult(
                handled = true,
                success = false,
                message = "当前已有备份或恢复任务，不能同时处理未完成事务",
                needsAttention = true,
            )
        }
        if (ReadingSessionRegistry.hasOpenReader()) {
            return RestoreRecoveryResult(
                handled = true,
                success = false,
                message = "阅读器仍打开，请先退回书架再处理未完成的恢复",
                needsAttention = true,
            )
        }
        return RestoreJournalRecovery.recover(
            store = journalStore,
            reader = readerStore,
            shelfView = shelfViewStore,
            files = files,
            onDataRestored = onSettingsRestored,
        )
    }

    /** 新备份/恢复前的统一点：先 checkpoint，再把崩溃遗留日志结算掉。 */
    fun recoverPendingOrThrow() {
        if (!RestoreJournalRecovery.hasPending(journalStore)) return
        if (ReadingSessionRegistry.hasOpenReader()) {
            throw ReadingBackupException("请先退回书架，处理上次未完成的恢复")
        }
        val result = RestoreJournalRecovery.recover(
            store = journalStore,
            reader = readerStore,
            shelfView = shelfViewStore,
            files = files,
            onDataRestored = onSettingsRestored,
        )
        if (result.needsAttention) throw ReadingBackupException(result.message)
    }

    fun checkpointOrThrow() {
        recoverPendingOrThrow()
        if (!ReadingSessionRegistry.checkpointAll()) {
            throw ReadingBackupException("当前阅读会话保存失败，请稍后重试")
        }
    }

    fun checkpointAndRecover() {
        checkpointOrThrow()
        if (!ReadingSessionRecovery.recover(statistics, sessions)) {
            throw ReadingBackupException("阅读会话结算失败，请稍后重试")
        }
    }

    /** 上次恢复中途被杀留下的临时文件不是书籍，启动新任务时清理即可。 */
    fun cleanupStaleTemps() {
        if (RestoreJournalRecovery.hasPending(journalStore)) return
        try {
            files.bookDirectory().listFiles { file ->
                file.name.startsWith(".summer-restore-") && file.name.endsWith(".tmp")
            }?.forEach { it.delete() }
        } catch (error: Exception) {
            AppLog.d("Backup", "stale temp cleanup failed ${AppLog.errorClass(error)}")
        }
    }
}
