package com.dsh.watchreader.backup

import android.content.Context
import android.net.Uri
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.AuxiliaryStores
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.reading.ReadingSessionRecovery
import com.dsh.watchreader.reading.ReadingSessionRegistry
import com.dsh.watchreader.repository.ReadingBackupStore
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 统一阅读数据备份入口。
 *
 * 旧版 JSON（v1/v2）接口保持不变；新版五类 ZIP 备份/恢复走同一把锁和同一套
 * checkpoint。任何时刻只允许一个备份或恢复任务；恢复计划阶段绝不写用户数据。
 */
internal class ReadingBackupManager(
    private val app: Context,
    private val files: BookFileAccess,
    private val repository: ReadingBackupRepository,
    storeRoot: ReaderStores? = null,
    auxiliaryRoot: AuxiliaryStores? = null,
    private val onSettingsRestored: () -> Unit = {},
) : ReadingBackupStore {
    private val stores: ReaderStores = storeRoot ?: ReaderStores(app)
    private val auxiliary: AuxiliaryStores = auxiliaryRoot ?: AuxiliaryStores(app)
    private val readerStore: ReadingKeyValueStore = SharedPreferencesReadingStore(stores.access)
    private val shelfViewStore: ReadingKeyValueStore = SharedPreferencesReadingStore(auxiliary.shelfView)
    private val shelfPreferences = ShelfPreferences(auxiliary.shelfView)
    private val fileStore = ReadingBackupFileStore(app)
    private val fullFileStore = FullBackupFileStore(app)
    private val snapshotter = BackupSnapshotCoordinator(
        readerStore, shelfViewStore, files, stores.settings,
    )
    private val journalStore = RestoreJournalStore(File(app.filesDir, "restore-journal"))
    private val transaction = FullBackupTransaction(
        readerStore, shelfViewStore, files, stores, shelfPreferences, journalStore, onSettingsRestored,
    )
    private val lock = Any()
    private var operation: String? = null
    private var restoreReserved = false

    // ---------------------------------------------------------------- 旧版入口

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
        if (restoreReserved) throw ReadingBackupException("已有恢复预览待确认，请先完成或取消该恢复")
        if (ReadingSessionRegistry.hasOpenReader()) {
            throw ReadingBackupException("请先退回书架（退出阅读器），再恢复阅读数据")
        }
        val backup = parseOrThrow(fileStore.readText(uri))
        val plan = buildPlan(backup)
        ReadingRestorePreparation(backup, plan.preview)
    }

    override fun applyRestore(preparation: ReadingRestorePreparation): ReadingRestoreResult = synchronized(lock) {
        if (restoreReserved) return ReadingRestoreResult(false, "已有恢复预览待确认，请先完成或取消该恢复")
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
            if (restoreReserved) {
                return ReadingRestoreResult(false, "已有恢复预览待确认，请先完成或取消该恢复")
            }
            if (ReadingSessionRegistry.hasOpenReader()) {
                return ReadingRestoreResult(false, "请先退回书架（退出阅读器），再恢复阅读数据")
            }
            applyPlan(buildPlan(backup))
        }
    }

    // ------------------------------------------------------------ 新版全量备份

    override fun fullBackupCategories(): List<BackupCategory> = BackupCategory.entries

    override fun suggestedBackupName(selection: BackupSelection): String {
        val ordered = selection.ordered().ifEmpty { BackupCategory.entries }
        return fullFileStore.suggestedName(ordered)
    }

    override fun previewBackup(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): BackupContentPreview = synchronized(lock) {
        begin("正在准备备份预览")
        try {
            cleanupStaleTemps()
            checkpointAndRecover()
            val snapshot = snapshotter.snapshot(selection, onProgress = onProgress)
            FullBackupImporter.previewExport(snapshot)
        } finally {
            end()
        }
    }

    override fun exportBackup(
        uri: Uri,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = synchronized(lock) {
        begin("正在备份")
        var temp: File? = null
        try {
            cleanupStaleTemps()
            checkpointAndRecover()
            val snapshot = snapshotter.snapshot(selection, onProgress = onProgress)
            temp = fullFileStore.createStagingFile()
            val exported = FullBackupExporter.export(
                snapshot = snapshot,
                target = temp,
                appVersion = fullFileStore.appVersion(),
                onProgress = onProgress,
            )
            val name = fullFileStore.displayName(uri)
            val copied = fullFileStore.copyToUri(exported.file, uri, onProgress)
            resultOf(exported.manifest, name, copied, location = name)
        } catch (error: Exception) {
            AppLog.w("Backup", "full export failed ${AppLog.errorClass(error)}")
            throw asBackupException(error, "备份失败")
        } finally {
            fullFileStore.delete(temp)
            end()
        }
    }

    override fun exportBackupToDownloads(
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullBackupExportResult = synchronized(lock) {
        begin("正在备份")
        var temp: File? = null
        try {
            cleanupStaleTemps()
            checkpointAndRecover()
            val snapshot = snapshotter.snapshot(selection, onProgress = onProgress)
            temp = fullFileStore.createStagingFile()
            val exported = FullBackupExporter.export(
                snapshot = snapshot,
                target = temp,
                appVersion = fullFileStore.appVersion(),
                onProgress = onProgress,
            )
            val name = fullFileStore.suggestedName(selection.ordered())
            val location = fullFileStore.writeToDownloads(exported.file, name, onProgress)
            resultOf(exported.manifest, name, exported.file.length(), location)
        } catch (error: Exception) {
            AppLog.w("Backup", "download export failed ${AppLog.errorClass(error)}")
            throw asBackupException(error, "备份失败")
        } finally {
            fullFileStore.delete(temp)
            end()
        }
    }

    private fun resultOf(
        manifest: FullBackupManifest,
        name: String,
        size: Long,
        location: String,
    ): FullBackupExportResult = FullBackupExportResult(
        ok = true,
        message = buildString {
            append("备份成功：")
            append(if (manifest.categories.size == BackupCategory.entries.size) "全量备份" else "单项备份")
            append(" · ")
            append(Label.time(manifest.createdAt))
            append(" · ")
            append(Label.bytes(size))
            append(" · 书籍 ")
            append(manifest.counts[BackupCategory.BOOKS] ?: 0)
            append(" 本")
        },
        fileName = name,
        createdAt = manifest.createdAt,
        sizeBytes = size,
        bookCount = manifest.counts[BackupCategory.BOOKS] ?: 0,
        counts = manifest.counts,
        location = location,
    )

    // -------------------------------------------------------- 启动事务恢复

    override fun recoverPendingRestore(): RestoreRecoveryResult = synchronized(lock) {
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
        RestoreJournalRecovery.recover(
            store = journalStore,
            reader = readerStore,
            shelfView = shelfViewStore,
            files = files,
            onDataRestored = onSettingsRestored,
        )
    }

    /** 任何可能读写用户数据的新任务开始前，先处理上次留下的恢复事务。 */
    private fun recoverPendingOrThrow() {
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

    // ------------------------------------------------------------ 新版恢复

    override fun prepareAnyRestore(
        uri: Uri,
        onProgress: BackupProgressListener?,
    ): AnyRestorePreparation = synchronized(lock) {
        if (ReadingSessionRegistry.hasOpenReader()) {
            throw ReadingBackupException("请先退回书架（退出阅读器），再恢复数据")
        }
        recoverPendingOrThrow()
        begin("正在读取备份")
        cleanupStaleTemps()
        var temp: File? = null
        try {
            temp = fullFileStore.copyToStaging(uri, onProgress)
            if (fullFileStore.isZip(temp)) {
                val parsed = FullBackupValidator.inspect(temp, onProgress = onProgress)
                val name = fullFileStore.displayName(uri)
                val selection = BackupSelection.of(parsed.categories)
                val plan = planRestore(parsed, selection, onProgress)
                val preview = plan.preview.copy(fileName = name)
                restoreReserved = true
                AnyRestorePreparation.Full(
                    FullRestorePreparation(parsed, name, preview),
                )
            } else {
                val text = fullFileStore.readLegacyText(temp)
                temp.delete()
                temp = null
                val backup = parseOrThrow(text)
                val plan = buildPlan(backup)
                restoreReserved = false
                AnyRestorePreparation.Legacy(ReadingRestorePreparation(backup, plan.preview))
            }
        } catch (error: Exception) {
            restoreReserved = false
            temp?.delete()
            throw asBackupException(error, "备份校验失败")
        } finally {
            end()
        }
    }

    override fun applyFullRestore(
        preparation: FullRestorePreparation,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullRestoreResult = synchronized(lock) {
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
        recoverPendingOrThrow()
        begin("正在恢复", allowReserved = true)
        try {
            cleanupStaleTemps()
            // 确认时重新检查书籍/章节等关键条件，不复用预览阶段的结论。
            // 只有本次确实恢复阅读时长时才结算旧日志；恢复书签/进度/设置不能
            // 借机改动未选中的时长数据。
            checkpointOrThrow()
            if (selection.contains(BackupCategory.READING_STATS) &&
                !ReadingSessionRecovery.recover(stores.statistics, stores.sessions)
            ) {
                return FullRestoreResult(false, "阅读会话结算失败，请稍后重试")
            }
            val plan = planRestore(preparation.parsed, selection, onProgress)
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
        } finally {
            restoreReserved = false
            preparation.close()
            end()
        }
    }

    override fun discardFullRestore(preparation: FullRestorePreparation) {
        synchronized(lock) {
            restoreReserved = false
            preparation.close()
        }
    }

    private fun planRestore(
        parsed: ParsedFullBackup,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullRestorePlan {
        val inventory = BookFilesInventory(files)
        return try {
            onProgress?.invoke(BackupProgress(stage = "检查本机书籍", total = 1))
            FullBackupImporter.plan(parsed, selection, inventory)
        } finally {
            inventory.close()
        }
    }

    // ---------------------------------------------------------------- 旧版实现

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
        recoverPendingOrThrow()
        if (!ReadingSessionRegistry.checkpointAll()) {
            throw ReadingBackupException("当前阅读会话保存失败，请稍后重试")
        }
    }

    /** 新备份/恢复前的统一点：先 checkpoint，再把崩溃遗留日志结算掉。 */
    private fun checkpointAndRecover() {
        checkpointOrThrow()
        if (!ReadingSessionRecovery.recover(stores.statistics, stores.sessions)) {
            throw ReadingBackupException("阅读会话结算失败，请稍后重试")
        }
    }

    private fun begin(label: String, allowReserved: Boolean = false) {
        if (operation != null) throw ReadingBackupException("已有备份或恢复任务正在进行，请稍候")
        if (restoreReserved && !allowReserved) {
            throw ReadingBackupException("已有恢复预览待确认，请先完成或取消该恢复")
        }
        operation = label
    }

    private fun end() {
        operation = null
    }

    /** 上次恢复中途被杀留下的临时文件不是书籍，启动新任务时清理即可。 */
    private fun cleanupStaleTemps() {
        if (RestoreJournalRecovery.hasPending(journalStore)) return
        try {
            files.bookDirectory().listFiles { file ->
                file.name.startsWith(".summer-restore-") && file.name.endsWith(".tmp")
            }?.forEach { it.delete() }
        } catch (error: Exception) {
            AppLog.d("Backup", "stale temp cleanup failed ${AppLog.errorClass(error)}")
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
        val localNames = files.bookFiles().mapTo(LinkedHashSet()) { it.name }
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
            val file = files.bookFile(book.name) ?: continue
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
            val file = files.bookFile(name)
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

    private fun asBackupException(error: Exception, fallback: String): ReadingBackupException =
        when (error) {
            is ReadingBackupException -> error
            else -> ReadingBackupException(
                error.message?.let { "$fallback：$it" } ?: fallback,
            )
        }

    private object Label {
        fun time(epochMs: Long): String = try {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
        } catch (_: Exception) {
            "时间未知"
        }

        fun bytes(size: Long): String = when {
            size >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", size / 1073741824.0)
            size >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", size / 1048576.0)
            size >= 1024L -> String.format(Locale.US, "%.1f KB", size / 1024.0)
            else -> "$size B"
        }
    }
}
