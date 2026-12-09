package com.dsh.watchreader.backup

import com.dsh.watchreader.diagnostics.AppLog
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.dsh.watchreader.Limits
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.reading.ReadingSessionRegistry
import com.dsh.watchreader.repository.ReadingBackupStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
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

    override fun exportToDownload(): String = synchronized(lock) {
        checkpointOrThrow()
        val backup = buildBackup()
        val json = serialize(backup)
        writeToDownload(json, "SummerRead-阅读数据-${timestamp()}.json")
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
        val backup = parseOrThrow(readText(uri))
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
        val json = ReadingBackupExporter.toJson(backup, appVersion())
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
            val fingerprint = if (book.contentFingerprint != null) fingerprint(file) else null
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
                val cost = file.length().coerceAtMost(2L * FINGERPRINT_SAMPLE_BYTES)
                if (fingerprintFilesLeft > 0 && cost <= fingerprintBytesLeft) {
                    fingerprintFilesLeft--
                    fingerprintBytesLeft -= cost
                    fingerprint(file)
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
        )
    }

    private fun formatOf(name: String): String =
        if (name.lowercase(Locale.ROOT).endsWith(".epub")) "EPUB" else "TXT"

    private fun readText(uri: Uri): String {
        var declared = -1L
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) declared = cursor.getLong(0)
            }
        } catch (error: Exception) {
            AppLog.d("Backup", "backup size query unavailable ${AppLog.errorClass(error)}")
        }
        if (declared > Limits.MAX_READING_BACKUP_BYTES) throw ReadingBackupException("备份文件过大")

        val output = ByteArrayOutputStream()
        val input = app.contentResolver.openInputStream(uri)
            ?: throw ReadingBackupException("备份文件读取失败")
        input.use { stream ->
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > Limits.MAX_READING_BACKUP_BYTES) throw ReadingBackupException("备份文件过大")
                output.write(buffer, 0, count)
            }
        }
        val bytes = output.toByteArray()
        if (bytes.isEmpty()) throw ReadingBackupException("备份文件为空")
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            throw ReadingBackupException("备份文件不是 UTF-8 文本")
        }
    }

    private fun writeToDownload(json: String, name: String): String {
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/SummerRead")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                val output = app.contentResolver.openOutputStream(uri)
                    ?: throw IOException("无法打开下载文件")
                try {
                    output.write(json.toByteArray(Charsets.UTF_8))
                    output.flush()
                } finally {
                    try {
                        output.close()
                    } catch (error: Exception) {
                        AppLog.w("Backup", "download stream close failed ${AppLog.errorClass(error)}")
                    }
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                app.contentResolver.update(uri, values, null, null)
                return "Download/SummerRead/$name"
            }
        } catch (error: Exception) {
            AppLog.w("Backup", "media store export unavailable ${AppLog.errorClass(error)}")
        }
        val directory = File(app.getExternalFilesDir(null), "backup")
        if (!directory.exists() && !directory.mkdirs()) throw ReadingBackupException("无法创建备份目录")
        val file = File(directory, name)
        FileOutputStream(file).use { output ->
            output.write(json.toByteArray(Charsets.UTF_8))
        }
        return file.absolutePath
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun appVersion(): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "unknown"
    } catch (_: Exception) {
        "unknown"
    }

    /** 采样指纹：大小 + 前 64 KiB + 后 64 KiB，足够发现同名文件被替换。 */
    private fun fingerprint(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        val size = file.length()
        digest.update(size.toString().toByteArray(Charsets.UTF_8))
        val head = ByteArray(FINGERPRINT_SAMPLE_BYTES)
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < head.size) {
                val read = input.read(head, offset, head.size - offset)
                if (read <= 0) break
                offset += read
            }
            if (offset > 0) digest.update(head, 0, offset)
        }
        if (size > FINGERPRINT_SAMPLE_BYTES) {
            RandomAccessFile(file, "r").use { input ->
                input.seek((size - FINGERPRINT_SAMPLE_BYTES).coerceAtLeast(0L))
                val tail = ByteArray(FINGERPRINT_SAMPLE_BYTES)
                var offset = 0
                while (offset < tail.size) {
                    val read = input.read(tail, offset, tail.size - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset > 0) digest.update(tail, 0, offset)
            }
        }
        hex(digest.digest())
    } catch (_: Exception) {
        null
    }

    private fun hex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for ((index, byte) in bytes.withIndex()) {
            val value = byte.toInt() and 0xFF
            out[index * 2] = digits[value ushr 4]
            out[index * 2 + 1] = digits[value and 0x0F]
        }
        return String(out)
    }

    private companion object {
        const val FINGERPRINT_SAMPLE_BYTES = 64 * 1024
    }
}
