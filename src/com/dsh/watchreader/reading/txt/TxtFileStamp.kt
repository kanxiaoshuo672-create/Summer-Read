package com.dsh.watchreader.reading.txt

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/** 轻量文件身份计算；只读首中尾各 4 KiB，不扫描整份正文。 */
internal object TxtFileStamp {
    private const val SAMPLE_BYTES = 4 * 1024
    private const val HASH_BYTES = 32

    /** Diagnostics/test counter: full-file hashes must not happen on every warm open. */
    internal val fullHashCalls = AtomicLong()

    fun of(file: File, includeContentHash: Boolean = false): TxtSourceStamp {
        if (!file.isFile) throw IOException("TXT 文件不存在")
        val attributes = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        } catch (_: Exception) {
            null
        }
        val size = attributes?.size() ?: file.length()
        val modified = attributes?.lastModifiedTime()?.toMillis() ?: file.lastModified()
        val key = attributes?.fileKey()?.toString()
        val ctime = runCatching {
            Files.getAttribute(file.toPath(), "unix:ctime")?.toString()
        }.getOrNull()
        val identity = listOfNotNull(key, ctime?.let { "ctime=$it" }).joinToString("|").ifEmpty { null }
        val stamp = TxtSourceStamp(size, modified, identity, sample(file, size))
        return if (includeContentHash) stamp.copy(contentHash = contentHash(file)) else stamp
    }

    fun bodySample(file: File): ByteArray = sample(file, file.length())

    /** Full SHA-256, used only by cache builds and explicit identity checks, never on every open. */
    fun contentHash(file: File): ByteArray {
        fullHashCalls.incrementAndGet()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    private fun sample(file: File, size: Long): ByteArray {
        if (size <= 0L) return ByteArray(HASH_BYTES)
        val digest = MessageDigest.getInstance("SHA-256")
        val middle = maxOf(0L, size / 2L - SAMPLE_BYTES / 2L)
        val tail = maxOf(0L, size - SAMPLE_BYTES)
        val positions = longArrayOf(0L, middle, tail)
        var previous = Long.MIN_VALUE
        RandomAccessFile(file, "r").use { input ->
            for (position in positions) {
                if (position == previous) continue
                previous = position
                val length = minOf(SAMPLE_BYTES.toLong(), size - position).toInt()
                val buffer = ByteArray(length)
                input.seek(position)
                input.readFully(buffer)
                updateLong(digest, position)
                updateLong(digest, length.toLong())
                digest.update(buffer)
            }
        }
        return digest.digest()
    }

    private fun updateLong(digest: MessageDigest, value: Long) {
        digest.update((value ushr 56).toByte())
        digest.update((value ushr 48).toByte())
        digest.update((value ushr 40).toByte())
        digest.update((value ushr 32).toByte())
        digest.update((value ushr 24).toByte())
        digest.update((value ushr 16).toByte())
        digest.update((value ushr 8).toByte())
        digest.update(value.toByte())
    }
}
