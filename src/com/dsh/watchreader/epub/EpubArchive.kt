package com.dsh.watchreader.epub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.dsh.watchreader.epubImageSampleSize
import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile

/**
 * Owns ZIP entry access, stream lifetimes, and the bounded decoded-image cache.
 * Streams are opened per call so a caller cannot keep the archive open by accident.
 */
internal class EpubArchive(file: File) : Closeable {
    private data class ImageKey(val path: String, val width: Int, val height: Int, val maxPixels: Int)

    private val zip = ZipFile(file)
    private var images: LruCache<ImageKey, Bitmap>? = null

    fun has(path: String): Boolean = zip.getEntry(path) != null

    fun size(path: String): Long = zip.getEntry(path)?.size ?: -1L

    /** Streams one entry; the caller must close it. Keeps large XHTML off the heap. */
    fun openStream(path: String): java.io.InputStream? {
        val entry = zip.getEntry(path) ?: return null
        return zip.getInputStream(entry)
    }

    fun read(path: String): ByteArray? {
        val entry = zip.getEntry(path) ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }
    }

    fun decodeImage(path: String, width: Int, height: Int, maxPixels: Int): Bitmap? {
        val key = ImageKey(path, width.coerceAtLeast(1), height.coerceAtLeast(1), maxPixels)
        cache().get(key)?.let { return it }
        val entry = zip.getEntry(path) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, bounds) }
        checkInterrupted()
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = epubImageSampleSize(bounds.outWidth, bounds.outHeight, key.width, key.height, maxPixels)
        }
        val bitmap = zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, options) }
        checkInterrupted()
        if (bitmap != null && bitmap.allocationByteCount <= IMAGE_CACHE_BYTES) cache().put(key, bitmap)
        return bitmap
    }

    private fun cache(): LruCache<ImageKey, Bitmap> = images ?: object : LruCache<ImageKey, Bitmap>(IMAGE_CACHE_BYTES) {
        override fun sizeOf(key: ImageKey, value: Bitmap) = value.allocationByteCount
    }.also { images = it }

    override fun close() {
        images?.evictAll()
        images = null
        zip.close()
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("EPUB decode cancelled")
    }

    private companion object {
        const val IMAGE_CACHE_BYTES = 2 * 1024 * 1024
    }
}
