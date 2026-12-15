package com.dsh.watchreader.backup

import android.net.Uri
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.reading.ReadingSessionRegistry
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 旧版 JSON/CSV 备份与恢复。
 *
 * 只处理 v1/v2 历史格式，保持原有字段、文案和匹配规则；新版 ZIP 事务不在这里实现。
 */
internal class LegacyBackupCoordinator(
    private val files: BookFileAccess,
    private val repository: ReadingBackupRepository,
    private val gate: BackupOperationGate,
    private val validation: BackupValidationService,
    private val fileStore: ReadingBackupFileStore,
) : LegacyBackupService {
    override fun exportToDownload(): String = synchronized(gate.lock) {
        gate.checkpointOrThrow()
        val backup = buildBackup()
        val json = validation.serialize(backup)
        fileStore.writeToDownload(json, "SummerRead-阅读数据-${fileStore.timestamp()}.json")
    }

    override fun exportJson(): String = synchronized(gate.lock) {
        gate.checkpointOrThrow()
        validation.serialize(buildBackup())
    }

    override fun exportCsv(): String = synchronized(gate.lock) {
        gate.checkpointOrThrow()
        val snapshot = repository.snapshot()
        val books = snapshot.books.mapValues { it.value.seconds }.toSortedMap()
        val normalized = ReadingBackupSanitizer.normalize(
            storedTotalSeconds = snapshot.totalSeconds,
            days = snapshot.days,
            bookSeconds = books.values.toList(),
        )
        val days = normalized.days.associate { it.date to it.seconds }.toSortedMap()
        ReadingBackupExporter.csv(days, books, normalized.totalSeconds)
    }

    override fun previewCurrent(): ReadingBackupPreview = synchronized(gate.lock) {
        gate.checkpointOrThrow()
        ReadingBackupImporter.previewForExport(buildBackup())
    }

    override fun prepareRestore(uri: Uri): ReadingRestorePreparation = synchronized(gate.lock) {
        if (gate.restoreReserved) throw ReadingBackupException("已有恢复预览待确认，请先完成或取消该恢复")
        if (ReadingSessionRegistry.hasOpenReader()) {
            throw ReadingBackupException("请先退回书架（退出阅读器），再恢复阅读数据")
        }
        // 旧格式也不能绕过上一轮中断的全量恢复事务；否则用户会在带未完成
        // 快照的情况下继续改数据，之后的恢复/回滚会面对混合状态。
        gate.recoverPendingOrThrow()
        val backup = validation.parseOrThrow(fileStore.readText(uri))
        val plan = validation.legacyPlan(backup)
        ReadingRestorePreparation(backup, plan.preview)
    }

    override fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult = synchronized(gate.lock) {
        if (gate.restoreReserved) return ReadingRestoreResult(false, "已有恢复预览待确认，请先完成或取消该恢复")
        if (ReadingSessionRegistry.hasOpenReader()) {
            return ReadingRestoreResult(false, "请先退回书架（退出阅读器），再恢复阅读数据")
        }
        try {
            gate.checkpointAndRecover()
        } catch (error: Exception) {
            return ReadingRestoreResult(false, error.message ?: "无法处理未完成的恢复事务")
        }
        // 文件可能在预览之后变化，确认时重新匹配，绝不复用旧的章节偏移结论。
        val plan = validation.legacyPlan(preparation.backup)
        applyPlan(plan)
    }

    override fun restoreText(json: String?): ReadingRestoreResult {
        if (ReadingSessionRegistry.hasOpenReader()) {
            return ReadingRestoreResult(false, "请先退回书架（退出阅读器），再恢复阅读数据")
        }
        val backup = when (val parsed = ReadingBackupValidator.parse(json)) {
            is ReadingBackupValidator.ParseResult.Success -> parsed.backup
            is ReadingBackupValidator.ParseResult.Failure -> {
                return ReadingRestoreResult(false, parsed.message)
            }
        }
        return synchronized(gate.lock) {
            if (gate.restoreReserved) {
                return ReadingRestoreResult(false, "已有恢复预览待确认，请先完成或取消该恢复")
            }
            if (ReadingSessionRegistry.hasOpenReader()) {
                return ReadingRestoreResult(false, "请先退回书架（退出阅读器），再恢复阅读数据")
            }
            try {
                gate.checkpointAndRecover()
            } catch (error: Exception) {
                return ReadingRestoreResult(false, error.message ?: "无法处理未完成的恢复事务")
            }
            applyPlan(validation.legacyPlan(backup))
        }
    }

    private fun applyPlan(plan: ReadingRestorePlan): ReadingRestoreResult {
        val ok = try {
            repository.apply(plan)
        } catch (error: Exception) {
            AppLog.w("Backup", "restore apply failed ${AppLog.errorClass(error)}")
            false
        }
        return if (ok) {
            val p = plan.preview
            ReadingRestoreResult(
                ok = true,
                legacy = plan.isLegacy,
                message = buildString {
                    append("已恢复 ")
                    if (plan.isLegacy) {
                        append("${p.dayCount} 天 / ${p.bookCount} 本书的阅读时长")
                    } else {
                        append("${plan.progressWrites.size} 本书进度 / ${p.dayCount} 天时长")
                        if (p.dayBookCount > 0) append(" / ${p.dayBookCount} 条每日明细")
                        val restoredCollections = plan.collections?.size ?: 0
                        if (restoredCollections > 0) append("，$restoredCollections 个合集")
                        if (p.pendingCount > 0) append("，${p.pendingCount} 本进度待匹配")
                    }
                },
                matched = p.matched,
                missing = p.missing,
                mismatch = p.mismatch,
                pending = p.pendingCount,
                books = p.bookCount,
                days = p.dayCount,
                rollbackFailed = repository.lastRollbackFailed,
            )
        } else {
            val message = if (repository.lastRollbackFailed) {
                "恢复失败，且回滚未能确认；请勿继续阅读，立即用备份重新恢复"
            } else {
                "恢复失败，本机阅读数据已回滚"
            }
            ReadingRestoreResult(
                ok = false,
                message = message,
                legacy = plan.isLegacy,
                matched = 0,
                missing = plan.preview.missing,
                mismatch = plan.preview.mismatch,
                pending = plan.pending.size,
                books = plan.books.size,
                days = plan.days.size,
                rollbackFailed = repository.lastRollbackFailed,
            )
        }
    }

    private fun buildBackup(): ReadingBackup {
        val snapshot = repository.snapshot()
        val entries = LinkedHashMap<String, LocalBookSnapshot>()
        val source = snapshot.bookList.ifEmpty { snapshot.books.values.toList() }
        for (local in source) entries.putIfAbsent(local.bookId ?: local.name, local)
        // 有 id 视图时 source 已覆盖当前书目；旧书名兼容键可能指向已删除/改名书，
        // 再合并会把同一段历史时长导出两次。只有纯旧数据才回退到 snapshot.books。
        if (snapshot.bookList.isEmpty()) {
            for ((name, local) in snapshot.books) {
                if (entries.values.any { it.name == name }) continue
                entries[local.bookId ?: name] = local
            }
        }
        snapshot.lastBookName?.let { name ->
            if (entries.values.none { it.name == name }) {
                entries[name] = LocalBookSnapshot(name, null, 0)
            }
        }
        var fingerprintFilesLeft = 128
        var fingerprintBytesLeft = 16L * 1024L * 1024L
        val books = entries.values
            .sortedWith(compareBy({ it.name }, { it.bookId.orEmpty() }))
            .map { local ->
                val name = local.name
                val file = files.bookFile(name)
                val progress = local.progress ?: snapshot.books[name]?.progress
                val fingerprint = if (file != null) {
                    val cost = file.length().coerceAtMost(2L * BookFingerprint.SAMPLE_BYTES)
                    if (fingerprintFilesLeft > 0 && cost <= fingerprintBytesLeft) {
                        fingerprintFilesLeft--
                        fingerprintBytesLeft -= cost
                        BookFingerprint.of(file)
                    } else {
                        null
                    }
                } else {
                    null
                }
                ReadingBackupBook(
                    name = name,
                    format = formatOf(name),
                    sizeBytes = file?.length()?.takeIf { it > 0 },
                    contentFingerprint = fingerprint,
                    seconds = local.seconds,
                    progress = progress,
                    bookId = local.bookId,
                )
            }
        // 历史版本可能留下不一致的时长数据；这里修平而不是拒绝导出，避免用户
        // 因为旧数据永远无法备份。
        val normalized = ReadingBackupSanitizer.normalize(
            storedTotalSeconds = snapshot.totalSeconds,
            days = snapshot.days,
            bookSeconds = books.map { it.seconds },
            dayBooks = snapshot.dayBooks,
        )

        val last = snapshot.lastBookName?.let { name ->
            ReadingBackupLastBook(name, snapshot.books[name]?.progress)
        } ?: books.asSequence()
            .filter { it.progress != null }
            .maxByOrNull { it.progress?.lastReadAt ?: 0L }
            ?.let { ReadingBackupLastBook(it.name, it.progress) }

        return ReadingBackup(
            format = ReadingBackupFormat.CURRENT,
            backupId = UUID.randomUUID().toString(),
            exportedAt = System.currentTimeMillis(),
            exportedAtText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
            timeZone = ZoneId.systemDefault().id,
            totalSeconds = normalized.totalSeconds,
            days = normalized.days.sortedBy { it.date },
            books = books,
            lastBook = last,
            pending = snapshot.pending,
            collections = snapshot.collections,
            dayBooks = normalized.dayBooks,
        )
    }

    private fun formatOf(name: String): String =
        if (name.lowercase(Locale.ROOT).endsWith(".epub")) "EPUB" else "TXT"
}
