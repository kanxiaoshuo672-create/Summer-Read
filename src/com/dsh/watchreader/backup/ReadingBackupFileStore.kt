package com.dsh.watchreader.backup

import android.os.Environment
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.diagnostics.AppLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份文件的系统 I/O：读取 SAF Uri、写入 Download/MediaStore、版本与时间戳。
 *
 * 与恢复计划/事务完全分离；这样 ReadingBackupManager 只保留一致性编排。
 */
internal class ReadingBackupFileStore(private val app: Context) {
    fun readText(uri: Uri): String {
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

    fun writeToDownload(json: String, name: String): String {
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

    fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    fun appVersion(): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "unknown"
    } catch (_: Exception) {
        "unknown"
    }
}
