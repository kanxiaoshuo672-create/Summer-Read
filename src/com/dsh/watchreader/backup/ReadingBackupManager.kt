package com.dsh.watchreader.backup

import com.dsh.watchreader.diagnostics.AppLog
import android.content.Context
import android.net.Uri
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.reading.ReadingSessionRegistry
import com.dsh.watchreader.repository.ReadingBackupStore
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 统一阅读数据备份入口：导出、预览、解析、确认恢复、CSV、Web 恢复。
 *
 * 所有会读写阅读数据的操作都串行化；导出/恢复前会强制 checkpoint 当前会话。
 * 恢复只在内存中解析和预演，用户确认后才进入 Repository 的单 Editor 事务。
 */
internal class ReadingBackupManager(
    private val app: Context,
    private val files: BookFiles,
    private val repository: ReadingBackupRepository,
) : ReadingBackupStore {
    private val lock = Any()
    private val fileStore = ReadingBackupFileStore(app)

    override fun exportToDownload(): String = synchronized(lock) {
        checkpointOrThrow()
        val backup = buildBackup()
        val json = serialize(backup)
        fileStore.writeToDownload(json, "SummerRead-阅读数据-${fileStore.timestamp()}.json")
    }

    override fun exportJson(): String = synchronized(lock) {
        checkpointOrThrow()
        serialize(buildBackup())
    }

    override fun exportCsv(): String = synchronized(lock) {
        checkpointOrThrow()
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

    override fun previewCurrent(): ReadingBackupPreview = synchronized(lock) {
        checkpointOrThrow()
        ReadingBackupImporter.previewForExport(buildBackup())
    }

    override fun prepareRestore(uri: Uri): ReadingRestorePreparation = synchronized(lock) {
        if (ReadingSessionRegistry.hasOpenReader()) {
            throw ReadingBackupException("请先退回书架（退出阅读器），再恢复阅读数据")
        }
        val backup = parseOrThrow(fileStore.readText(uri))
        val plan = buildPlan(backup)
        ReadingRestorePreparation(backup, plan.preview)
    }

    override fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult = synchronized(lock) {
        if (ReadingSessionRegistry.hasOpenReader()) {
            return ReadingRestoreResult(false, "请先退回书架（退出阅读器），再恢复阅读数据")
        }
        // 文件可能在预览之后变化，确认时重新匹配，绝不复用旧的章节偏移结论。
        val plan = buildPlan(preparation.backup)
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
        return synchronized(lock) {
            if (ReadingSessionRegistry.hasOpenReader()) {
                return ReadingRestoreResult(false, "请先退回书架（退出阅读器），再恢复阅读数据")
            }
            applyPlan(buildPlan(backup))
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

    private fun checkpointOrThrow() {
        if (!ReadingSessionRegistry.checkpointAll()) {
            throw ReadingBackupException("当前阅读会话保存失败，请稍后重试")
        }
    }

    private fun serialize(backup: ReadingBackup): String {
        val json = ReadingBackupExporter.toJson(backup, fileStore.appVersion())
        ReadingBackupExporter.checkSize(json)
        return json
    }

    private fun parseOrThrow(text: String): ReadingBackup =
        when (val parsed = ReadingBackupValidator.parse(text)) {
            is ReadingBackupValidator.ParseResult.Success -> parsed.backup
            is ReadingBackupValidator.ParseResult.Failure -> throw ReadingBackupException(parsed.message)
        }

    private fun buildPlan(backup: ReadingBackup): ReadingRestorePlan {
        val snapshot = repository.snapshot()
        val localNames = files.list().mapTo(LinkedHashSet()) { it.name }
        val infos = localInfos(backup)
        return try {
            ReadingBackupImporter.plan(
                backup = backup,
                localBooks = infos,
                localNames = localNames,
                existingPending = snapshot.pending,
                importedAt = System.currentTimeMillis(),
            )
        } catch (error: ReadingBackupException) {
            throw error
        } catch (error: Exception) {
            throw ReadingBackupException(error.message ?: "生成恢复计划失败")
        }
    }

    private fun localInfos(backup: ReadingBackup): Map<String, LocalBookInfo> {
        if (backup.isLegacy) return emptyMap()
        val result = LinkedHashMap<String, LocalBookInfo>()
        for (book in backup.books) {
            val file = files.find(book.name) ?: continue
            val fingerprint = if (book.contentFingerprint != null) BookFingerprint.of(file) else null
            result[book.name] = LocalBookInfo(
                name = book.name,
                format = formatOf(book.name),
                sizeBytes = file.length(),
                fingerprint = fingerprint,
                chapterCount = if (book.progress != null) chapterCount(file) else null,
            )
        }
        return result
    }

    private fun chapterCount(file: File): Int? = try {
        val book = ReadingEngine.open(file)
        try {
            book.chapterCount()
        } finally {
            book.close()
        }
    } catch (error: Exception) {
        AppLog.d("Backup", "chapter count unavailable ${AppLog.errorClass(error)}")
        null
    }

    private fun buildBackup(): ReadingBackup {
        val snapshot = repository.snapshot()
        val names = LinkedHashSet<String>()
        names.addAll(snapshot.books.keys)
        snapshot.lastBookName?.let { names.add(it) }
        var fingerprintFilesLeft = 128
        var fingerprintBytesLeft = 16L * 1024L * 1024L
        val books = names.sorted().map { name ->
            val local = snapshot.books[name]
            val file = files.find(name)
            val progress = local?.progress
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
                seconds = local?.seconds ?: 0,
                progress = progress,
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
