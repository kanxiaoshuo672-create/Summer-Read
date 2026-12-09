package com.dsh.watchreader.epub

import com.dsh.watchreader.diagnostics.AppLog
import java.io.Closeable
import java.io.File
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

    fun read(path: String): ByteArray? {
        val target = entry(path) ?: return null
        return zip.getInputStream(target).use { it.readBytes() }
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
