package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.engine.ReadingEngine
import java.io.File
import java.util.Locale

/**
 * 备份数据校验与恢复计划生成。
 *
 * 只做“解析、校验、生成计划”，不写用户数据、不推进事务日志。旧版 JSON 与新版 ZIP
 * 共用这里的比较规则（书名、大小、指纹、章节数），避免两套恢复路径得出不同结论。
 */
internal class BackupValidationService(
    private val files: BookFileAccess,
    private val repository: ReadingBackupRepository,
    private val fileStore: ReadingBackupFileStore,
) {
    fun serialize(backup: ReadingBackup): String {
        val json = ReadingBackupExporter.toJson(backup, fileStore.appVersion())
        ReadingBackupExporter.checkSize(json)
        return json
    }

    fun parseOrThrow(text: String): ReadingBackup =
        when (val parsed = ReadingBackupValidator.parse(text)) {
            is ReadingBackupValidator.ParseResult.Success -> parsed.backup
            is ReadingBackupValidator.ParseResult.Failure -> throw ReadingBackupException(parsed.message)
        }

    /** 旧版 JSON 的恢复计划：只恢复时长、进度和合集。 */
    fun legacyPlan(backup: ReadingBackup): ReadingRestorePlan {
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

    /** 新版 ZIP 的恢复计划：先检查本机书籍，再决定新增/冲突/待匹配。 */
    fun fullPlan(
        parsed: ParsedFullBackup,
        selection: BackupSelection,
        onProgress: BackupProgressListener?,
    ): FullRestorePlan = BookFilesInventory(files).use { inventory ->
        onProgress?.invoke(BackupProgress(stage = "检查本机书籍", total = 1))
        FullBackupImporter.plan(parsed, selection, inventory)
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
            book.canonicalChapterCount()
        } finally {
            book.close()
        }
    } catch (error: Exception) {
        AppLog.d("Backup", "chapter count unavailable ${AppLog.errorClass(error)}")
        null
    }

    private fun formatOf(name: String): String =
        if (name.lowercase(Locale.ROOT).endsWith(".epub")) "EPUB" else "TXT"
}
