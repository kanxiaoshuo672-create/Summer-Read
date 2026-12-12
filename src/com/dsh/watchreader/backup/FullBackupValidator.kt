package com.dsh.watchreader.backup

import com.dsh.watchreader.Limits
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * 全量 ZIP 的严格校验。
 *
 * 不依赖 ZIP 内部顺序：先按 manifest 建立期望条目集合，再逐条核对实际条目、
 * 大小、SHA-256、压缩比和路径安全；多一个文件、少一个文件、重复路径、路径
 * 穿越或空文件都会拒绝。
 */
internal object FullBackupValidator {
    private const val MAX_ZIP_FIELD_BYTES = 64 * 1024

    fun inspect(
        archive: File,
        nowMs: Long = System.currentTimeMillis(),
        onProgress: BackupProgressListener? = null,
    ): ParsedFullBackup {
        if (!archive.isFile) throw ReadingBackupException("备份文件不存在")
        if (archive.length() <= 0) throw ReadingBackupException("备份文件为空")
        if (archive.length() > Limits.MAX_FULL_BACKUP_ARCHIVE_BYTES) {
            throw ReadingBackupException("备份文件过大")
        }
        val zip = try {
            ZipFile(archive)
        } catch (_: ZipException) {
            throw ReadingBackupException("备份 ZIP 已损坏")
        } catch (_: Exception) {
            throw ReadingBackupException("无法打开备份 ZIP")
        }
        try {
            val entries = LinkedHashMap<String, ZipEntry>()
            val enumeration = zip.entries()
            var count = 0
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                count++
                if (count > Limits.MAX_FULL_BACKUP_ENTRIES) throw ReadingBackupException("备份文件条目过多")
                val name = entry.name
                if (entry.isDirectory || name.endsWith("/")) throw ReadingBackupException("备份包含目录条目")
                if (!FullBackupCodec.safePath(name)) throw ReadingBackupException("备份包含非法路径：$name")
                if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
                    throw ReadingBackupException("备份包含不支持的压缩方式：$name")
                }
                if (entry.size > 0 && entry.crc < 0) {
                    throw ReadingBackupException("备份文件缺少 CRC：$name")
                }
                if ((entry.extra?.size ?: 0) > MAX_ZIP_FIELD_BYTES ||
                    (entry.comment?.length ?: 0) > MAX_ZIP_FIELD_BYTES
                ) {
                    throw ReadingBackupException("备份文件元数据异常：$name")
                }
                if (entries.put(name, entry) != null) throw ReadingBackupException("备份包含重复路径：$name")
            }
            val manifestEntry = entries[FullBackupFormat.MANIFEST]
                ?: throw ReadingBackupException("备份缺少 manifest.json")
            val manifestBytes = readEntry(zip, manifestEntry, Limits.MAX_FULL_BACKUP_MANIFEST_BYTES)
            val manifest = try {
                FullBackupCodec.parseManifest(String(manifestBytes, Charsets.UTF_8), nowMs)
            } catch (error: BackupFormatException) {
                throw ReadingBackupException(error.message ?: "备份清单损坏")
            }
            val expected = LinkedHashMap<String, BackupManifestFile>()
            for (file in manifest.files) expected[file.path] = file

            val actual = entries.keys.filter { it != FullBackupFormat.MANIFEST }.toSet()
            val missing = expected.keys - actual
            if (missing.isNotEmpty()) {
                throw ReadingBackupException("备份缺少清单中的文件：${missing.first()}")
            }
            val extra = actual - expected.keys
            if (extra.isNotEmpty()) {
                throw ReadingBackupException("备份包含清单外的文件：${extra.first()}")
            }
            var totalBytes = 0L
            var totalCompressedBytes = 0L
            for ((path, entry) in entries) {
                if (path == FullBackupFormat.MANIFEST) continue
                val declared = expected[path] ?: throw ReadingBackupException("备份包含未声明的文件：$path")
                if (entry.size < 0) throw ReadingBackupException("备份文件大小未知：$path")
                if (entry.size > Limits.MAX_FULL_BACKUP_ENTRY_BYTES) {
                    throw ReadingBackupException("备份内单文件过大：$path")
                }
                if (entry.compressedSize <= 0 && entry.size > 0) {
                    throw ReadingBackupException("备份文件压缩信息异常：$path")
                }
                // 数据 JSON 用 200 倍上限；书籍保留更宽松的 500 倍上限，避免把
                // 高度重复的合法 TXT 一票否决，同时仍拦截极端压缩炸弹。
                val ratioLimit = if (declared.bookName == null) {
                    Limits.MAX_FULL_BACKUP_COMPRESSION_RATIO
                } else {
                    Limits.MAX_FULL_BACKUP_BOOK_COMPRESSION_RATIO
                }
                if (entry.size > 1024L * 1024L && entry.compressedSize > 0 &&
                    entry.size / entry.compressedSize > ratioLimit
                ) {
                    throw ReadingBackupException("备份文件压缩比异常：$path")
                }
                if (entry.size != declared.size) throw ReadingBackupException("备份文件大小与清单不一致：$path")
                if (entry.size > Limits.MAX_FULL_BACKUP_TOTAL_BYTES - totalBytes) {
                    throw ReadingBackupException("备份解压后总大小过大")
                }
                totalBytes += entry.size
                if (entry.compressedSize > Long.MAX_VALUE - totalCompressedBytes) {
                    throw ReadingBackupException("备份压缩信息溢出")
                }
                totalCompressedBytes += entry.compressedSize
            }
            if (totalBytes > 1024L * 1024L && totalCompressedBytes > 0 &&
                totalBytes / totalCompressedBytes > Limits.MAX_FULL_BACKUP_TOTAL_COMPRESSION_RATIO
            ) {
                throw ReadingBackupException("备份总体压缩比异常")
            }
            val declaredBookBytes = manifest.files.filter { it.bookName != null }.sumOf { it.size }
            if (manifest.bookBytes != declaredBookBytes) {
                throw ReadingBackupException("备份书籍总大小与清单不一致")
            }

            // 逐条校验 SHA-256。数据文件顺便读入解析，书籍只流式计算，不占内存。
            val dataBytes = LinkedHashMap<String, ByteArray>()
            val totalVerifyBytes = manifest.files.sumOf { it.size }
            var doneBytes = 0L
            for ((index, file) in manifest.files.withIndex()) {
                onProgress?.invoke(
                    BackupProgress(
                        stage = "校验备份",
                        done = index,
                        total = manifest.files.size,
                        bytesDone = doneBytes,
                        bytesTotal = totalVerifyBytes,
                        label = file.path,
                    ),
                )
                val entry = entries[file.path] ?: throw ReadingBackupException("备份文件缺失：${file.path}")
                try {
                    if (file.bookName == null) {
                        val bytes = readEntry(zip, entry, Limits.MAX_FULL_BACKUP_DATA_BYTES)
                        verify(bytes, file)
                        dataBytes[file.path] = bytes
                        doneBytes += bytes.size
                    } else {
                        verifyStream(zip, entry, file) { read -> doneBytes += read }
                    }
                } catch (error: ReadingBackupException) {
                    throw error
                } catch (error: Exception) {
                    throw ReadingBackupException(
                        "备份文件已截断或损坏：${file.path}",
                    )
                }
                onProgress?.invoke(
                    BackupProgress(
                        stage = "校验备份",
                        done = index + 1,
                        total = manifest.files.size,
                        bytesDone = doneBytes,
                        bytesTotal = totalVerifyBytes,
                        label = file.path,
                    ),
                )
            }

            val shelf = manifest.categories.takeIf { BackupCategory.BOOKS in it }?.let {
                parseData<com.dsh.watchreader.backup.ShelfBackup>(dataBytes, BackupCategory.BOOKS) {
                    FullBackupCodec.parseShelf(it)
                }
            }
            val stats = manifest.categories.takeIf { BackupCategory.READING_STATS in it }?.let {
                parseData(dataBytes, BackupCategory.READING_STATS) {
                    FullBackupCodec.parseStats(it, nowMs)
                }
            }
            val bookmarks = manifest.categories.takeIf { BackupCategory.BOOKMARKS in it }?.let {
                parseData(dataBytes, BackupCategory.BOOKMARKS) {
                    FullBackupCodec.parseBookmarks(it)
                }
            }
            val progress = manifest.categories.takeIf { BackupCategory.READING_PROGRESS in it }?.let {
                parseData(dataBytes, BackupCategory.READING_PROGRESS) {
                    FullBackupCodec.parseProgress(it, nowMs)
                }
            }
            val settings = manifest.categories.takeIf { BackupCategory.SETTINGS in it }?.let {
                parseData(dataBytes, BackupCategory.SETTINGS) {
                    FullBackupCodec.parseSettings(it)
                }
            }
            val bookEntries = manifest.files.filter { it.bookName != null }.associateBy { it.bookName!! }
            if (BackupCategory.BOOKS in manifest.categories) {
                val shelfBooks = shelf?.books?.associateBy { it.identity.name }.orEmpty()
                if (shelfBooks.keys != bookEntries.keys) {
                    throw ReadingBackupException("书架清单与书籍文件不一致")
                }
                for ((name, book) in shelfBooks) {
                    val entry = bookEntries[name] ?: throw ReadingBackupException("书籍文件缺失：$name")
                    if (entry.size != book.identity.sizeBytes ||
                        !entry.sha256.equals(book.identity.sha256, ignoreCase = true) ||
                        !entry.bookFormat.equals(book.identity.format, ignoreCase = true)
                    ) {
                        throw ReadingBackupException("书架身份信息与书籍文件不一致：$name")
                    }
                }
                val referenced = LinkedHashSet<String>()
                bookmarks?.books?.forEach { referenced.add(it.identity.name) }
                progress?.books?.forEach { referenced.add(it.identity.name) }
                val missingReference = referenced.firstOrNull { it !in shelfBooks.keys }
                if (missingReference != null) {
                    throw ReadingBackupException("书签/进度引用了未备份的书籍：$missingReference")
                }
            } else if (bookEntries.isNotEmpty()) {
                throw ReadingBackupException("未备份书架类别却包含书籍文件")
            }
            val parsed = ParsedFullBackup(
                archive = archive,
                manifest = manifest,
                shelf = shelf,
                stats = stats,
                bookmarks = bookmarks,
                progress = progress,
                settings = settings,
                bookEntries = bookEntries,
            )
            validateCounts(manifest, parsed)
            return parsed
        } finally {
            runCatching { zip.close() }
        }
    }

    private fun validateCounts(manifest: FullBackupManifest, parsed: ParsedFullBackup) {
        for (category in manifest.categories) {
            val actual = parsed.count(category)
            val declared = manifest.counts[category] ?: 0
            if (actual != declared) {
                throw ReadingBackupException("${category.title}数量与清单不一致")
            }
        }
    }

    private fun <T> parseData(
        data: Map<String, ByteArray>,
        category: BackupCategory,
        parse: (String) -> T,
    ): T {
        val bytes = data[category.dataPath] ?: throw ReadingBackupException("缺少${category.title}数据")
        return try {
            parse(String(bytes, Charsets.UTF_8))
        } catch (error: BackupFormatException) {
            throw ReadingBackupException("${category.title}数据损坏：${error.message ?: "格式错误"}")
        }
    }

    private fun verify(bytes: ByteArray, file: BackupManifestFile) {
        if (bytes.size.toLong() != file.size) throw ReadingBackupException("文件大小与清单不一致：${file.path}")
        val sha = BookDigest.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        if (!sha.equals(file.sha256, ignoreCase = true)) {
            throw ReadingBackupException("文件 SHA-256 校验失败：${file.path}")
        }
    }

    private fun verifyStream(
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

    private fun readEntry(zip: ZipFile, entry: ZipEntry, limit: Long): ByteArray {
        if (entry.size > limit) throw ReadingBackupException("备份内文件过大：${entry.name}")
        val output = ByteArrayOutputStream()
        zip.getInputStream(entry).use { input -> copyLimited(input, output, limit, entry.name) }
        return output.toByteArray()
    }

    private fun copyLimited(input: InputStream, output: ByteArrayOutputStream, limit: Long, name: String) {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (total > limit) throw ReadingBackupException("备份内文件过大：$name")
            output.write(buffer, 0, read)
        }
    }
}
