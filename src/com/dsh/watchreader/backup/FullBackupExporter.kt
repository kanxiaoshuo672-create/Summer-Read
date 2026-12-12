package com.dsh.watchreader.backup

import com.dsh.watchreader.Limits
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 把一致性快照写成 ZIP：数据 JSON 与书籍原文分开，manifest 最后写入并记录每个
 * 条目的路径、大小和 SHA-256。写完立即重新打开校验，失败不返回可用的备份。
 */
internal object FullBackupExporter {
    fun export(
        snapshot: FullBackupSnapshot,
        target: File,
        appVersion: String,
        platform: String = FullBackupFormat.PLATFORM,
        now: Long = System.currentTimeMillis(),
        onProgress: BackupProgressListener? = null,
    ): ExportedFullBackup {
        val files = ArrayList<BackupManifestFile>()
        val counts = LinkedHashMap<BackupCategory, Int>()
        val totalBytes = snapshot.totalBookBytes
        var doneBytes = 0L
        try {
            ZipOutputStream(FileOutputStream(target).buffered()).use { zip ->
                for (category in snapshot.selection.ordered()) {
                    val (json, count) = dataJson(snapshot, category)
                    val bytes = json.toByteArray(Charsets.UTF_8)
                    if (bytes.size > Limits.MAX_FULL_BACKUP_DATA_BYTES) {
                        throw ReadingBackupException("${category.title}数据过大")
                    }
                    val sha = sha256(bytes)
                    val entry = ZipEntry(category.dataPath)
                    entry.time = snapshot.createdAt
                    zip.putNextEntry(entry)
                    zip.write(bytes)
                    zip.closeEntry()
                    files.add(BackupManifestFile(category.dataPath, bytes.size.toLong(), sha, category))
                    counts[category] = count
                }
                if (snapshot.selection.contains(BackupCategory.BOOKS)) {
                    var index = 0
                    for (book in snapshot.books) {
                        onProgress?.invoke(
                            BackupProgress(
                                stage = "打包书籍",
                                done = index,
                                total = snapshot.books.size,
                                bytesDone = doneBytes,
                                bytesTotal = totalBytes,
                                label = book.name,
                            ),
                        )
                        val beforeSize = book.file.length()
                        val beforeModified = book.file.lastModified()
                        if (beforeSize != book.sizeBytes || beforeModified != book.modifiedAt) {
                            throw ReadingBackupException("书籍文件在备份过程中发生变化：${book.name}")
                        }
                        val entry = ZipEntry(FullBackupFormat.BOOKS_DIR + book.name)
                        entry.time = snapshot.createdAt
                        zip.putNextEntry(entry)
                        val digest = MessageDigest.getInstance("SHA-256")
                        var written = 0L
                        FileInputStream(book.file).use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                zip.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                written += read
                                doneBytes += read
                                onProgress?.invoke(
                                    BackupProgress(
                                        stage = "打包书籍",
                                        done = index,
                                        total = snapshot.books.size,
                                        bytesDone = doneBytes,
                                        bytesTotal = totalBytes,
                                        label = book.name,
                                    ),
                                )
                            }
                        }
                        zip.closeEntry()
                        if (written != book.sizeBytes) {
                            throw ReadingBackupException("书籍文件在备份过程中发生变化：${book.name}")
                        }
                        val sha = BookDigest.hex(digest.digest())
                        if (!sha.equals(book.sha256, ignoreCase = true)) {
                            throw ReadingBackupException("书籍文件内容与快照不一致：${book.name}")
                        }
                        files.add(
                            BackupManifestFile(
                                path = FullBackupFormat.BOOKS_DIR + book.name,
                                size = written,
                                sha256 = sha,
                                category = BackupCategory.BOOKS,
                                bookName = book.name,
                                bookFormat = book.format,
                            ),
                        )
                        index++
                    }
                }
                val manifest = FullBackupManifest(
                    formatVersion = FullBackupFormat.VERSION,
                    backupId = UUID.randomUUID().toString(),
                    createdAt = snapshot.createdAt,
                    createdAtText = snapshot.createdAtText,
                    timeZone = snapshot.timeZone,
                    appVersion = appVersion,
                    platform = platform,
                    categories = snapshot.selection.ordered(),
                    counts = counts,
                    files = files,
                    bookBytes = totalBytes,
                )
                val manifestBytes = FullBackupCodec.encodeManifest(manifest).toByteArray(Charsets.UTF_8)
                if (manifestBytes.size > Limits.MAX_FULL_BACKUP_MANIFEST_BYTES) {
                    throw ReadingBackupException("备份清单过大")
                }
                val entry = ZipEntry(FullBackupFormat.MANIFEST)
                entry.time = snapshot.createdAt
                zip.putNextEntry(entry)
                zip.write(manifestBytes)
                zip.closeEntry()
            }
        } catch (error: Exception) {
            target.delete()
            throw error
        }
        // 独立重新打开 ZIP，按 manifest 核对每个条目的 SHA-256；打包成功不等于备份可用。
        val parsed = try {
            FullBackupValidator.inspect(target, now, onProgress)
        } catch (error: Exception) {
            target.delete()
            throw if (error is ReadingBackupException) error
            else ReadingBackupException("备份文件校验失败：${error.message ?: "未知错误"}")
        }
        return ExportedFullBackup(target, parsed.manifest)
    }

    private fun dataJson(snapshot: FullBackupSnapshot, category: BackupCategory): Pair<String, Int> =
        when (category) {
            BackupCategory.BOOKS -> {
                val shelf = snapshot.shelf ?: throw ReadingBackupException("书架快照缺失")
                FullBackupCodec.encodeShelf(shelf) to shelf.books.size
            }
            BackupCategory.READING_STATS -> {
                val stats = snapshot.stats ?: throw ReadingBackupException("阅读统计快照缺失")
                FullBackupCodec.encodeStats(stats) to stats.recordCount
            }
            BackupCategory.BOOKMARKS -> {
                val bookmarks = snapshot.bookmarks ?: throw ReadingBackupException("书签快照缺失")
                FullBackupCodec.encodeBookmarks(bookmarks) to bookmarks.bookmarkCount
            }
            BackupCategory.READING_PROGRESS -> {
                val progress = snapshot.progress ?: throw ReadingBackupException("阅读进度快照缺失")
                FullBackupCodec.encodeProgress(progress) to progress.progressCount
            }
            BackupCategory.SETTINGS -> {
                val settings = snapshot.settings ?: throw ReadingBackupException("设置快照缺失")
                FullBackupCodec.encodeSettings(settings) to settings.count
            }
        }

    private fun sha256(bytes: ByteArray): String =
        BookDigest.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
