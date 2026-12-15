package com.dsh.watchreader.backup

import android.os.Environment
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.diagnostics.AppLog
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全量备份的系统文件 I/O：SAF 读写、临时 ZIP、下载目录兜底和真实字节进度。
 *
 * 这里不解析 ZIP 内容，也不写 SharedPreferences；Manager 负责事务和清理。
 */
internal class FullBackupFileStore(private val app: Context) {
    private fun stagingDirectory(): File =
        File(app.getExternalFilesDir(null) ?: app.cacheDir, "backup-temp")

    fun createStagingFile(): File {
        val directory = stagingDirectory()
        if (!directory.exists() && !directory.mkdirs()) {
            throw ReadingBackupException("无法创建备份临时目录")
        }
        // 进程被杀留下的旧临时 ZIP 不必永久占空间；只清理一天前的文件。
        // 与传输任务的断点保留窗口一致，避免清理仍在等待重连的备份源文件。
        val cutoff = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) file.delete()
        }
        return File.createTempFile("summer-read-", ".zip", directory)
    }

    /**
     * 给 Summer Link 发送用的本地 ZIP：放在缓存目录，传输期间可读，下次备份时清理
     * 过期文件。文件名保留 SummerRead-*.zip 前缀，手机端据此识别为备份。
     */
    fun createLinkOutboxFile(categories: List<BackupCategory>): File {
        val directory = File(app.cacheDir, "link-outbox")
        if (!directory.exists() && !directory.mkdirs()) {
            throw ReadingBackupException("无法创建 Summer Link 备份目录")
        }
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) file.delete()
        }
        val name = suggestedName(categories)
        var target = File(directory, name)
        var index = 1
        while (target.exists() && index <= 99) {
            target = File(directory, name.removeSuffix(".zip") + "-$index.zip")
            index++
        }
        if (target.exists()) throw ReadingBackupException("Summer Link 备份文件过多")
        return target
    }

    fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    fun suggestedName(categories: List<BackupCategory>, stamp: String = timestamp()): String {
        val suffix = if (categories.size == BackupCategory.entries.size) "FullBackup" else "Backup"
        return "SummerRead-$suffix-$stamp.zip"
    }

    fun displayName(uri: Uri): String {
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0)
            }
        } catch (error: Exception) {
            AppLog.d("Backup", "display name unavailable ${AppLog.errorClass(error)}")
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "backup.zip"
    }

    fun declaredSize(uri: Uri): Long {
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0)
            }
        } catch (error: Exception) {
            AppLog.d("Backup", "backup size query unavailable ${AppLog.errorClass(error)}")
        }
        return -1L
    }

    /**
     * 先把用户选择的文件复制到应用缓存。SAF 输入流不一定支持随机访问，ZipFile
     * 需要可 seek 的本地文件；复制时同时限制声明大小和实际大小，避免压缩炸弹。
     */
    fun copyToStaging(uri: Uri, onProgress: BackupProgressListener? = null): File {
        val declared = declaredSize(uri)
        if (declared > Limits.MAX_FULL_BACKUP_ARCHIVE_BYTES) {
            throw ReadingBackupException("备份文件过大")
        }
        ensureFreeSpace(declared.coerceAtLeast(0L))
        val target = createStagingFile()
        var total = 0L
        try {
            val input = app.contentResolver.openInputStream(uri)
                ?: throw ReadingBackupException("无法读取备份文件")
            input.use { stream ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        total += count
                        if (total > Limits.MAX_FULL_BACKUP_ARCHIVE_BYTES) {
                            throw ReadingBackupException("备份文件过大")
                        }
                        output.write(buffer, 0, count)
                        onProgress?.invoke(
                            BackupProgress(
                                stage = "读取备份文件",
                                bytesDone = total,
                                bytesTotal = declared.takeIf { it > 0 } ?: 0L,
                            ),
                        )
                    }
                    output.flush()
                }
            }
        } catch (error: Exception) {
            target.delete()
            throw error
        }
        if (total <= 0) {
            target.delete()
            throw ReadingBackupException("备份文件为空")
        }
        return target
    }

    fun isZip(file: File): Boolean {
        if (file.length() < 4) return false
        return try {
            FileInputStream(file).use { input ->
                val head = ByteArray(4)
                val read = input.read(head)
                read >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 旧版 JSON 备份读取；只用于非 ZIP 文件，大小受旧版上限约束。 */
    fun readLegacyText(file: File): String {
        if (file.length() > Limits.MAX_READING_BACKUP_BYTES) throw ReadingBackupException("备份文件过大")
        val bytes = try {
            FileInputStream(file).use { it.readBytes() }
        } catch (_: Exception) {
            throw ReadingBackupException("备份文件读取失败")
        }
        if (bytes.isEmpty()) throw ReadingBackupException("备份文件为空")
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            throw ReadingBackupException("备份文件不是 UTF-8 文本或 ZIP")
        }
    }

    /** 把已经校验过的临时 ZIP 复制到用户通过 SAF 选择的位置。 */
    fun copyToUri(source: File, uri: Uri, onProgress: BackupProgressListener? = null): Long {
        val total = source.length()
        var written = 0L
        try {
            val output = try {
                app.contentResolver.openOutputStream(uri, "wt")
            } catch (_: Exception) {
                null
            } ?: app.contentResolver.openOutputStream(uri)
                ?: throw ReadingBackupException("无法写入备份文件")
            output.use { stream ->
                FileInputStream(source).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        stream.write(buffer, 0, count)
                        written += count
                        onProgress?.invoke(
                            BackupProgress(
                                stage = "写入备份文件",
                                bytesDone = written,
                                bytesTotal = total,
                            ),
                        )
                    }
                }
                stream.flush()
            }
        } catch (error: Exception) {
            // 不删除用户通过 SAF 选中的目标：它可能是原有文件，删除的破坏性大于
            // 留下一个未完成的 ZIP。调用方会明确报告失败，校验器也会拒绝它。
            throw error
        }
        if (written != total) {
            throw ReadingBackupException("备份文件写入不完整，目标文件可能不完整")
        }
        return written
    }

    /** 没有文件选择器时保存到系统下载目录；返回用户可读路径。 */
    fun writeToDownloads(
        source: File,
        name: String,
        onProgress: BackupProgressListener? = null,
    ): String {
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/SummerRead")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                try {
                    copyToUri(source, uri, onProgress)
                } catch (error: Exception) {
                    runCatching { app.contentResolver.delete(uri, null, null) }
                    throw error
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                app.contentResolver.update(uri, values, null, null)
                return "Download/SummerRead/$name"
            }
        } catch (error: Exception) {
            AppLog.w("Backup", "media store full backup unavailable ${AppLog.errorClass(error)}")
            if (error is ReadingBackupException) throw error
        }
        val directory = File(app.getExternalFilesDir(null), "backup")
        if (!directory.exists() && !directory.mkdirs()) throw ReadingBackupException("无法创建备份目录")
        val target = File(directory, name)
        try {
            val total = source.length()
            var written = 0L
            FileInputStream(source).use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        output.write(buffer, 0, count)
                        written += count
                        onProgress?.invoke(
                            BackupProgress(
                                stage = "写入备份文件",
                                bytesDone = written,
                                bytesTotal = total,
                            ),
                        )
                    }
                    output.flush()
                }
            }
            if (written != total) throw ReadingBackupException("备份文件保存不完整")
        } catch (error: Exception) {
            target.delete()
            throw ReadingBackupException("备份文件保存失败")
        }
        return target.absolutePath
    }

    fun ensureFreeSpace(bytes: Long) {
        if (bytes <= 0) return
        val usable = stagingDirectory().usableSpace
        if (usable in 1 until bytes + 8L * 1024L * 1024L) {
            throw ReadingBackupException("存储空间不足，无法创建备份文件")
        }
    }

    fun delete(file: File?) {
        if (file != null && file.exists()) file.delete()
    }

    fun appVersion(): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "unknown"
    } catch (_: Exception) {
        "unknown"
    }
}
