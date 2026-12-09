package com.dsh.watchreader.backup

import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * 书籍内容采样指纹：大小 + 前 64 KiB + 后 64 KiB。
 *
 * 只依赖 java.io，可在 host JVM 验证；不读取 SharedPreferences，也不打开 Book。
 * 读取失败返回 null，由备份调用方决定是否省略该字段。
 */
internal object BookFingerprint {
    const val SAMPLE_BYTES = 64 * 1024

    fun of(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        val size = file.length()
        digest.update(size.toString().toByteArray(Charsets.UTF_8))
        val head = ByteArray(SAMPLE_BYTES)
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < head.size) {
                val read = input.read(head, offset, head.size - offset)
                if (read <= 0) break
                offset += read
            }
            if (offset > 0) digest.update(head, 0, offset)
        }
        if (size > SAMPLE_BYTES) {
            RandomAccessFile(file, "r").use { input ->
                input.seek((size - SAMPLE_BYTES).coerceAtLeast(0L))
                val tail = ByteArray(SAMPLE_BYTES)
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
}
