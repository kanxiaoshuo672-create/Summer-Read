package com.dsh.watchreader.backup

import android.net.Uri
import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.reading.ReadingSessionRecovery
import com.dsh.watchreader.reading.ReadingSessionRegistry
import java.io.File

/**
 * 新版 ZIP 恢复的导入协调：读取备份、校验、生成计划、预留恢复、执行事务。
 *
 * 预览阶段绝不写用户数据；确认时重新生成计划，不复用预览结论。恢复事务、日志、
 * 回滚仍由 [FullBackupTransaction] / [RestoreJournalRecovery] 负责。
 */
internal class BackupRestoreCoordinator(
    private val gate: BackupOperationGate,
    private val fileStore: FullBackupFileStore,
    private val transaction: FullBackupTransaction,
    private val validation: BackupValidationService,
    private val statistics: ReadingStatisticsStore,
    private val sessions: ReadingSessionStore,
    private val onSettingsRestored: () -> Unit,
) {
    fun prepare(
        uri: Uri,
        onProgress: BackupProgressListener?,
    ): AnyRestorePreparation = synchronized(gate.lock) {
        if (ReadingSessionRegistry.hasOpenReader()) {
            throw ReadingBackupException("请先退回书架（退出阅读器），再恢复数据")
        }
        gate.recoverPendingOrThrow()
        gate.begin("正在读取备份")
        gate.cleanupStaleTemps()
        var temp: File? = null
        try {
            temp = fileStore.copyToStaging(uri, onProgress)
            if (fileStore.isZip(temp)) {
                val parsed = FullBackupValidator.inspect(temp, onProgress = onProgress)
                val name = fileStore.displayName(uri)
                val selection = BackupSelection.of(parsed.categories)
                val plan = validation.fullPlan(parsed, selection, onProgress)
                val preview = plan.preview.copy(fileName = name)
                gate.reserveRestore()
                AnyRestorePreparation.Full(
                    FullRestorePreparation(parsed, name, preview),
                )
            } else {
                val text = fileStore.readLegacyText(temp)
                temp.delete()
                temp = null
                val backup = validation.parseOrThrow(text)
                val plan = validation.legacyPlan(backup)
                gate.releaseRestore()
                AnyRestorePreparation.Legacy(ReadingRestorePreparation(backup, plan.preview))
            }
        } catch (error: Exception) {
            gate.releaseRestore()
            temp?.delete()
            throw asBackupException(error, "备份校验失败")
        } catch (_: OutOfMemoryError) {
            gate.releaseRestore()
            temp?.delete()
            throw ReadingBackupException("备份过大或内存不足")
        } finally {
            gate.end()
        }
    }

    fun apply(
        preparation: FullRestorePreparation,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullRestoreResult = synchronized(gate.lock) {
        if (ReadingSessionRegistry.hasOpenReader()) {
            return FullRestoreResult(false, "请先退回书架（退出阅读器），再恢复数据")
        }
        if (selection.isEmpty) return FullRestoreResult(false, "请至少选择一个恢复类别")
        if (!preparation.parsed.archive.isFile) {
            return FullRestoreResult(false, "备份临时文件已被清理，请重新选择备份文件")
        }
        for (category in selection.categories) {
            if (category !in preparation.parsed.categories) {
                return FullRestoreResult(false, "备份不包含${category.title}，不能恢复该类别")
            }
        }
        gate.recoverPendingOrThrow()
        gate.begin("正在恢复", allowReserved = true)
        try {
            gate.cleanupStaleTemps()
            // 确认时重新检查书籍/章节等关键条件，不复用预览阶段的结论。
            // 只有本次确实恢复阅读时长时才结算旧日志；恢复书签/进度/设置不能
            // 借机改动未选中的时长数据。
            gate.checkpointOrThrow()
            if (selection.contains(BackupCategory.READING_STATS) &&
                !ReadingSessionRecovery.recover(statistics, sessions)
            ) {
                return FullRestoreResult(false, "阅读会话结算失败，请稍后重试")
            }
            val plan = validation.fullPlan(preparation.parsed, selection, onProgress)
            val result = transaction.execute(preparation.parsed, plan, onProgress)
            if (result.ok) onSettingsRestored()
            return result
        } catch (error: Exception) {
            AppLog.w("Backup", "full restore failed ${AppLog.errorClass(error)}")
            return FullRestoreResult(
                ok = false,
                message = asBackupException(error, "恢复失败").message ?: "恢复失败",
                rollbackFailed = false,
            )
        } catch (_: OutOfMemoryError) {
            AppLog.w("Backup", "full restore out of memory")
            return FullRestoreResult(
                ok = false,
                message = "恢复失败：内存不足",
                rollbackFailed = false,
            )
        } finally {
            gate.releaseRestore()
            preparation.close()
            gate.end()
        }
    }

    fun discard(preparation: FullRestorePreparation) {
        synchronized(gate.lock) {
            gate.releaseRestore()
            preparation.close()
        }
    }

    private fun asBackupException(error: Exception, fallback: String): ReadingBackupException =
        when (error) {
            is ReadingBackupException -> error
            else -> ReadingBackupException(
                error.message?.let { "$fallback：$it" } ?: fallback,
            )
        }
}
