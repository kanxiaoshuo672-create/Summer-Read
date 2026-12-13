package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 备份内容的完整性校验：大小与 SHA-256。
 *
 * 数据文件整块校验，书籍流式校验，避免把大书读进内存。这里不解析业务模型，
 * 也不决定类别数量，只对单个条目负责。
 */
internal object FullBackupVerifier {
    fun verifyBytes(bytes: ByteArray, file: BackupManifestFile) {
        if (bytes.size.toLong() != file.size) {
            throw ReadingBackupException("文件大小与清单不一致：${file.path}")
        }
        val sha = BookDigest.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        if (!sha.equals(file.sha256, ignoreCase = true)) {
            throw ReadingBackupException("文件 SHA-256 校验失败：${file.path}")
        }
    }

    fun verifyStream(
        zip: ZipFile,
        entry: ZipEntry,
        file: BackupManifestFile,
        onRead: (Long) -> Unit = {},
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        zip.getInputStream(entry).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                size += read
                onRead(read.toLong())
                if (size > Limits.MAX_FULL_BACKUP_ENTRY_BYTES) {
                    throw ReadingBackupException("备份内单文件过大：${file.path}")
                }
            }
        }
        if (size != file.size) throw ReadingBackupException("文件大小与清单不一致：${file.path}")
        val sha = BookDigest.hex(digest.digest())
        if (!sha.equals(file.sha256, ignoreCase = true)) {
            throw ReadingBackupException("文件 SHA-256 校验失败：${file.path}")
        }
    }
}
