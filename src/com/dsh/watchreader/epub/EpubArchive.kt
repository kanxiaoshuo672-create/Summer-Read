package com.dsh.watchreader.epub

import com.dsh.watchreader.diagnostics.AppLog
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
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
    }

    private val zip = ZipFile(file)
    private val closed = AtomicBoolean(false)

    fun has(path: String): Boolean = entry(path) != null

    fun size(path: String): Long = entry(path)?.size ?: -1L

    /** Streams one entry; the caller must close it. Keeps large XHTML off the heap. */
    fun openStream(path: String): java.io.InputStream? {
        val target = entry(path) ?: return null
        return zip.getInputStream(target)
    }

    /**
     * 读取小型元数据/CSS/导航文件。OPF/NCX/nav 和样式表是可控的 EPUB 内部资源，
     * 不能让一个异常大的 entry 在解析前就把整个文件读进内存。
     */
    fun read(path: String, limit: Long = MAX_BUFFERED_ENTRY_BYTES): ByteArray? {
        val target = entry(path) ?: return null
        if (target.size > limit) throw IOException("EPUB 资源过大：$path")
        val bytes = zip.getInputStream(target).use { it.readBytes() }
        if (bytes.size > limit) throw IOException("EPUB 资源过大：$path")
        return bytes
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
