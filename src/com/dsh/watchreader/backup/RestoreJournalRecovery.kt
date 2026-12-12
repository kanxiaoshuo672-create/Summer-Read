package com.dsh.watchreader.backup

import com.dsh.watchreader.data.BookFileCoordinator
import com.dsh.watchreader.diagnostics.AppLog
import java.io.File

/** 启动恢复的处理结果；needsAttention 表示日志/快照保留，必须明确告知用户。 */
internal data class RestoreRecoveryResult(
    val handled: Boolean,
    val success: Boolean,
    val message: String,
    val needsAttention: Boolean = false,
    val transactionId: String? = null,
)

/**
 * 应用启动后以及新备份/恢复任务开始前的未完成事务恢复。
 *
 * 策略：
 * - PREPARING / SNAPSHOTTED：尚未写用户数据，清临时文件和日志。
 * - RESTORING_BOOKS / RESTORING_DATA：回到事务前快照，并按日志记录删除本次发布的书。
 * - VERIFYING：已写入但最终校验未完成；无法重建验证计划，保守回滚。
 * - COMMITTING：verify() 已通过；当前阅读数据摘要与日志一致、已发布书籍仍能
 *   通过 SHA-256 校验时完成提交，否则回滚。无法判断时保留日志和快照。
 * - ROLLING_BACK：继续执行尚未完成的幂等回滚。
 * - COMPLETED / ROLLED_BACK：只清理日志目录。
 * - FAILED_RECOVERY_REQUIRED：保留现场，要求用户重新恢复或人工处理。
 */
internal object RestoreJournalRecovery {
    fun hasPending(store: RestoreJournalStore): Boolean = store.loadAll().isNotEmpty()

    fun recover(
        store: RestoreJournalStore,
        reader: ReadingKeyValueStore,
        shelfView: ReadingKeyValueStore,
        files: BookFileAccess,
        onDataRestored: () -> Unit = {},
    ): RestoreRecoveryResult {
        val loaded = store.loadAll()
        if (loaded.isEmpty()) {
            return RestoreRecoveryResult(false, true, "没有未完成的恢复事务")
        }
        var handled = 0
        val messages = ArrayList<String>()
        var needsAttention = false
        var lastTransaction: String? = null
        for (item in loaded) {
            lastTransaction = item.journal?.transactionId ?: item.directory.name
            val result = try {
                process(item, store, reader, shelfView, files, onDataRestored)
            } catch (error: Exception) {
                AppLog.w("Backup", "restore journal recovery failed ${AppLog.errorClass(error)}")
                RestoreRecoveryResult(
                    handled = true,
                    success = false,
                    message = "恢复事务 ${item.directory.name} 处理失败：${error.message ?: "未知错误"}",
                    needsAttention = true,
                    transactionId = lastTransaction,
                )
            }
            if (result.handled) handled++
            if (result.needsAttention) needsAttention = true
            if (result.handled) messages.add(result.message)
        }
        val message = when {
            messages.isEmpty() -> "没有需要恢复的事务"
            messages.size == 1 -> messages.first()
            else -> "处理 ${messages.size} 个恢复事务：" + messages.joinToString("；")
        }
        return RestoreRecoveryResult(
            handled = handled > 0,
            success = !needsAttention,
            message = message,
            needsAttention = needsAttention,
            transactionId = lastTransaction,
        )
    }

    private fun process(
        loaded: LoadedRestoreJournal,
        store: RestoreJournalStore,
        reader: ReadingKeyValueStore,
        shelfView: ReadingKeyValueStore,
        files: BookFileAccess,
        onDataRestored: () -> Unit,
    ): RestoreRecoveryResult {
        val journal = loaded.journal
        if (journal == null) {
            return RestoreRecoveryResult(
                handled = true,
                success = false,
                message = "发现损坏的恢复事务日志：${loaded.error ?: loaded.directory.name}",
                needsAttention = true,
                transactionId = loaded.directory.name,
            )
        }
        return when (journal.phase) {
            RestorePhase.PREPARING, RestorePhase.SNAPSHOTTED -> {
                cleanup(store, journal, files, deleteSnapshots = true)
                RestoreRecoveryResult(
                    handled = true,
                    success = true,
                    message = "已清理未写入数据的恢复事务",
                    transactionId = journal.transactionId,
                )
            }
            RestorePhase.COMPLETED, RestorePhase.ROLLED_BACK -> {
                val deleted = store.delete(journal)
                RestoreRecoveryResult(
                    handled = true,
                    success = deleted,
                    message = if (deleted) "已清理完成的事务日志" else "事务日志清理失败，将在下次启动重试",
                    needsAttention = !deleted,
                    transactionId = journal.transactionId,
                )
            }
            RestorePhase.FAILED_RECOVERY_REQUIRED -> RestoreRecoveryResult(
                handled = true,
                success = false,
                message = "恢复事务需要人工处理：${journal.lastError ?: "上次回滚未完成"}",
                needsAttention = true,
                transactionId = journal.transactionId,
            )
            // VERIFYING 只表示“已写入、尚未完成最终校验”。进程在这里死亡时
            // 无法重建当时的完整验证计划，保守回滚比把未验证数据当成成功更安全。
            RestorePhase.VERIFYING,
            RestorePhase.RESTORING_BOOKS,
            RestorePhase.RESTORING_DATA,
            RestorePhase.ROLLING_BACK,
            -> rollback(store, reader, shelfView, files, journal, onDataRestored)
            // COMMITTING 只在 verify() 成功后进入，摘要和已发布书籍仍要复核。
            RestorePhase.COMMITTING -> tryCommit(
                store, reader, shelfView, files, journal, onDataRestored,
            )
        }
    }

    /** 验证阶段中断：数据摘要一致则继续提交，否则回到快照。 */
    private fun tryCommit(
        store: RestoreJournalStore,
        reader: ReadingKeyValueStore,
        shelfView: ReadingKeyValueStore,
        files: BookFileAccess,
        journal: RestoreJournal,
        onDataRestored: () -> Unit,
    ): RestoreRecoveryResult {
        val expectedReader = journal.expectedReaderDigest
        val expectedShelf = journal.expectedShelfDigest
        val same = expectedReader != null && expectedShelf != null &&
            store.digest(reader.snapshot()) == expectedReader &&
            store.digest(shelfView.snapshot()) == expectedShelf
        if (!same || !publishedBooksValid(files, journal.books)) {
            AppLog.w("Backup", "restore commit conditions changed; rolling back")
            return rollback(store, reader, shelfView, files, journal, onDataRestored)
        }
        var next = journal
        try {
            next = store.markCompleted(next)
            store.delete(next)
            runCatching { onDataRestored() }
            return RestoreRecoveryResult(
                handled = true,
                success = true,
                message = "上次恢复已通过校验并完成提交",
                transactionId = journal.transactionId,
            )
        } catch (error: Exception) {
            // 数据已经写入且校验通过，但日志没能推进；下次启动还可以继续尝试。
            AppLog.w("Backup", "restore commit journal update failed ${AppLog.errorClass(error)}")
            return RestoreRecoveryResult(
                handled = true,
                success = false,
                message = "恢复数据已写入，但事务日志未能完成；下次启动将继续校验",
                needsAttention = true,
                transactionId = journal.transactionId,
            )
        }
    }

    internal fun rollback(
        store: RestoreJournalStore,
        reader: ReadingKeyValueStore,
        shelfView: ReadingKeyValueStore,
        files: BookFileAccess,
        journal: RestoreJournal,
        onDataRestored: () -> Unit,
    ): RestoreRecoveryResult {
        var current = journal
        try {
            if (current.phase != RestorePhase.ROLLING_BACK) {
                current = store.update(current.copy(phase = RestorePhase.ROLLING_BACK))
            }
            val beforeReader = store.readSnapshot(current, reader = true)
            val beforeShelf = store.readSnapshot(current, reader = false)
            restoreSnapshot(reader, beforeReader)
            restoreSnapshot(shelfView, beforeShelf)
            val booksDeleted = deleteCreatedBooks(files, current.books)
            val tempsDeleted = deleteTemps(files, current)
            if (!booksDeleted || !tempsDeleted) {
                throw ReadingBackupException("回滚时未能删除本次新增的书籍或临时文件")
            }
            current = store.markRolledBack(current)
            store.delete(current)
            runCatching { onDataRestored() }
            return RestoreRecoveryResult(
                handled = true,
                success = true,
                message = "未完成的恢复已回滚到恢复前数据",
                transactionId = journal.transactionId,
            )
        } catch (error: Exception) {
            AppLog.w("Backup", "restore journal rollback failed ${AppLog.errorClass(error)}")
            val reason = error.message ?: "回滚失败"
            runCatching { store.markFailed(current, reason) }
            return RestoreRecoveryResult(
                handled = true,
                success = false,
                message = "恢复事务回滚失败，已保留快照和日志：$reason",
                needsAttention = true,
                transactionId = journal.transactionId,
            )
        }
    }

    private fun restoreSnapshot(reader: ReadingKeyValueStore, before: Map<String, Any?>) {
        val current = reader.snapshot()
        if (!reader.commit(current.keys, before)) {
            throw ReadingBackupException("恢复事务快照写回失败")
        }
    }

    /** 只删除有事务记录、且内容与事务记录一致的书籍；已匹配的本地书不进入记录。 */
    private fun deleteCreatedBooks(files: BookFileAccess, books: List<RestoreJournalBook>): Boolean {
        var ok = true
        val directory = files.bookDirectory()
        for (book in books) {
            try {
                FullBackupCodec.validateBookName(book.name, "恢复事务书籍")
            } catch (_: Exception) {
                ok = false
                continue
            }
            // 只有“已经确认发布”或“发布前已登记临时文件”的记录才有删除资格。
            // 仅计划、尚未开始的记录不能因为本机恰好有同内容文件就删除它。
            if (!book.published && book.temporaryFile == null) continue
            val target = File(directory, book.name)
            if (!target.isFile) continue
            val matches = target.length() == book.sizeBytes &&
                BookDigest.sha256(target).equals(book.sha256, ignoreCase = true)
            if (!matches) {
                // 文件名可能被其他任务占用；没有内容证据时不删除。
                continue
            }
            if (!BookFileCoordinator.delete(target) && target.exists()) ok = false
        }
        return ok
    }

    private fun publishedBooksValid(files: BookFileAccess, books: List<RestoreJournalBook>): Boolean {
        val directory = files.bookDirectory()
        for (book in books) {
            if (!book.published) continue
            val target = File(directory, book.name)
            if (!target.isFile || target.length() != book.sizeBytes) return false
            if (!BookDigest.sha256(target).equals(book.sha256, ignoreCase = true)) return false
        }
        return true
    }

    private fun deleteTemps(files: BookFileAccess, journal: RestoreJournal): Boolean {
        var ok = true
        val directory = files.bookDirectory()
        val names = LinkedHashSet<String>()
        names.addAll(journal.tempFiles)
        journal.books.mapNotNullTo(names) { it.temporaryFile }
        for (name in names) {
            if (name.contains('/') || name.contains('\\') || name == "." || name == "..") {
                ok = false
                continue
            }
            val file = File(directory, name)
            if (file.isFile && !file.delete() && file.exists()) ok = false
        }
        return ok
    }

    private fun cleanup(
        store: RestoreJournalStore,
        journal: RestoreJournal,
        files: BookFileAccess,
        deleteSnapshots: Boolean,
    ) {
        deleteTemps(files, journal)
        if (deleteSnapshots) store.delete(journal)
    }
}
