package com.dsh.watchreader.backup

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** 书籍文件的完整 SHA-256；流式计算，不在内存里保存整本书。 */
internal object BookDigest {
    fun sha256(file: File, onChunk: ((Long) -> Unit)? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var readTotal = 0L
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                digest.update(buffer, 0, count)
                readTotal += count
                onChunk?.invoke(readTotal)
            }
        }
        return hex(digest.digest())
    }

    fun hex(bytes: ByteArray): String {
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
