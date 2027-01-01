package com.dsh.watchreader.epub

import com.dsh.watchreader.diagnostics.AppLog
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * EPUB ZIP 容器的唯一所有者：entry 查询、流生命周期与关闭。
 *
 * 图片解码/缓存已移到 EpubImageLoader；这里不再持有 Bitmap，也不理解 XHTML/CSS。
 * close() 幂等：第二次 close 是 no-op，之后所有 entry 访问以确定的
 * IllegalStateException 失败，而不是触碰已关闭的 ZipFile。
 */
internal class EpubArchive(file: File) : Closeable {
    private companion object {
        const val TAG = "EpubArchive"

        /** OPF、container.xml、NCX、nav 和 CSS 的读取上限；正文/图片走流式路径。 */
        const val MAX_BUFFERED_ENTRY_BYTES = 8L * 1024L * 1024L
        const val READ_BUFFER_BYTES = 8 * 1024
    }

    private val zip = ZipFile(file)
    private val closed = AtomicBoolean(false)

    fun has(path: String): Boolean = entry(path) != null

    fun size(path: String): Long = entry(path)?.size ?: -1L

    /**
     * Streams one entry; the caller must close it. Keeps large XHTML off the heap.
     * When [limit] is set, the actual inflated byte count is bounded even if the
     * ZIP central directory lies about the declared size.
     */
    fun openStream(path: String, limit: Long = Long.MAX_VALUE): java.io.InputStream? {
        require(limit >= 0L) { "EPUB stream limit must not be negative" }
        val target = entry(path) ?: return null
        if (target.size > limit) throw IOException("EPUB 资源过大：$path")
        val stream = zip.getInputStream(target)
        return if (limit == Long.MAX_VALUE) stream else LimitedInputStream(stream, limit, path)
    }

    /**
     * 读取小型元数据/CSS/导航文件。OPF/NCX/nav 和样式表是可控的 EPUB 内部资源，
     * 不能让一个异常大的 entry 在解析前就把整个文件读进内存。
     */
    fun read(path: String, limit: Long = MAX_BUFFERED_ENTRY_BYTES): ByteArray? {
        require(limit >= 0L) { "EPUB resource limit must not be negative" }
        val target = entry(path) ?: return null
        // Central-directory size is untrusted: a malformed EPUB can declare a tiny
        // entry while its DEFLATE stream expands to much more. Never use readBytes().
        if (target.size > limit) throw IOException("EPUB 资源过大：$path")
        val expected = target.size
        val output = ByteArrayOutputStream(minOf(limit, 64L * 1024L).toInt().coerceAtLeast(32))
        val crc = CRC32()
        var total = 0L
        val buffer = ByteArray(READ_BUFFER_BYTES)
        zip.getInputStream(target).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > limit) throw IOException("EPUB 资源过大：$path")
                output.write(buffer, 0, read)
                crc.update(buffer, 0, read)
            }
        }
        // ZipFile's stream does not validate CRC; do it here after a complete,
        // bounded read. Oversized entries above fail before reaching this point.
        if (expected >= 0L && (total != expected || crc.value != target.crc)) {
            throw IOException("EPUB 资源校验失败：$path")
        }
        return output.toByteArray()
    }

    private fun entry(path: String): ZipEntry? {
        check(!closed.get()) { "EPUB archive already closed" }
        return zip.getEntry(path)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            zip.close()
        } catch (error: Exception) {
            // 调用方仍需知道释放失败；BookLease 会把异常归类记录。
            AppLog.w(TAG, "zip close failed ${AppLog.errorClass(error)}")
            throw error
        }
    }
}

private class LimitedInputStream(
    input: java.io.InputStream,
    private val limit: Long,
    private val path: String,
) : FilterInputStream(input) {
    private var read = 0L

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) addRead(1)
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val value = super.read(b, off, len)
        if (value > 0) addRead(value.toLong())
        return value
    }

    private fun addRead(amount: Long) {
        read += amount
        if (read > limit) throw IOException("EPUB 资源过大：$path")
    }
}
