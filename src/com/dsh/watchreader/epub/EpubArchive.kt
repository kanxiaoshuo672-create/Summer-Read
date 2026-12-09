package com.dsh.watchreader.epub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.epubImageSampleSize
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

/**
 * Owns ZIP entry access, stream lifetimes, and the bounded decoded-image cache.
 * Streams are opened per call so a caller cannot keep the archive open by accident.
 *
 * close() is idempotent: a second close is a no-op, and all later entry access fails
 * with a deterministic IllegalStateException instead of touching a closed ZipFile.
 */
internal class EpubArchive(file: File) : Closeable {
    private companion object {
        const val TAG = "EpubArchive"
        const val IMAGE_CACHE_BYTES = 2 * 1024 * 1024
    }

    private data class ImageKey(val path: String, val width: Int, val height: Int, val maxPixels: Int)

    private val zip = ZipFile(file)
    private val closed = AtomicBoolean(false)
    private var images: LruCache<ImageKey, Bitmap>? = null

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

    fun decodeImage(path: String, width: Int, height: Int, maxPixels: Int): Bitmap? {
        val key = ImageKey(path, width.coerceAtLeast(1), height.coerceAtLeast(1), maxPixels)
        cache().get(key)?.let { return it }
        val target = entry(path) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        zip.getInputStream(target).use { BitmapFactory.decodeStream(it, null, bounds) }
        checkInterrupted()
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = epubImageSampleSize(bounds.outWidth, bounds.outHeight, key.width, key.height, maxPixels)
        }
        val bitmap = zip.getInputStream(target).use { BitmapFactory.decodeStream(it, null, options) }
        checkInterrupted()
        if (bitmap != null && bitmap.allocationByteCount <= IMAGE_CACHE_BYTES) cache().put(key, bitmap)
        return bitmap
    }

    private fun entry(path: String): java.util.zip.ZipEntry? {
        check(!closed.get()) { "EPUB archive already closed" }
        return zip.getEntry(path)
    }

    private fun cache(): LruCache<ImageKey, Bitmap> = images ?: object : LruCache<ImageKey, Bitmap>(IMAGE_CACHE_BYTES) {
        override fun sizeOf(key: ImageKey, value: Bitmap) = value.allocationByteCount
    }.also { images = it }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        images?.evictAll()
        images = null
        try {
            zip.close()
        } catch (error: Exception) {
            // 调用方仍需知道释放失败；BookLease 会把异常归类记录。
            AppLog.w(TAG, "zip close failed ${AppLog.errorClass(error)}")
            throw error
        }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("EPUB decode cancelled")
    }
}
