package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * 备份 ZIP 的结构校验与受限读取。
 *
 * 只回答“这个 ZIP 结构是否可信”：条目数量、路径安全、压缩方式、CRC/元数据、
 * 重复路径与单文件读取上限；清单语义、类别解析和跨类别一致性由
 * [FullBackupValidator] 负责。
 */
internal class FullBackupZipInspector private constructor(
    val zip: ZipFile,
    val entries: LinkedHashMap<String, ZipEntry>,
) : Closeable {
    fun readEntry(entry: ZipEntry, limit: Long): ByteArray {
        if (entry.size > limit) throw ReadingBackupException("备份内文件过大：${entry.name}")
        val output = ByteArrayOutputStream()
        zip.getInputStream(entry).use { input -> copyLimited(input, output, limit, entry.name) }
        return output.toByteArray()
    }

    override fun close() {
        runCatching { zip.close() }
    }

    companion object {
        private const val MAX_ZIP_FIELD_BYTES = 64 * 1024

        fun open(archive: File): FullBackupZipInspector {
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
                    if (count > Limits.MAX_FULL_BACKUP_ENTRIES) {
                        throw ReadingBackupException("备份文件条目过多")
                    }
                    val name = entry.name
                    if (entry.isDirectory || name.endsWith("/")) {
                        throw ReadingBackupException("备份包含目录条目")
                    }
                    if (!FullBackupCodec.safePath(name)) {
                        throw ReadingBackupException("备份包含非法路径：$name")
                    }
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
                    if (entries.put(name, entry) != null) {
                        throw ReadingBackupException("备份包含重复路径：$name")
                    }
                }
                return FullBackupZipInspector(zip, entries)
            } catch (error: Throwable) {
                runCatching { zip.close() }
                throw error
            }
        }

        private fun copyLimited(
            input: InputStream,
            output: ByteArrayOutputStream,
            limit: Long,
            name: String,
        ) {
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
}
