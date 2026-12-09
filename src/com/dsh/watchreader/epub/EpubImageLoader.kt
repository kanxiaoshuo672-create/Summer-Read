package com.dsh.watchreader.epub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.dsh.watchreader.epubImageSampleSize
import java.util.concurrent.CancellationException

/**
 * EPUB 图片解码与有界 LRU 缓存。
 *
 * EpubArchive 只负责 ZIP entry/流生命周期；这里负责采样、解码和缓存，避免容器
 * 同时承担两种职责。真实 Bitmap 解码依赖 Android，缺失资源与采样决策仍可在
 * host JVM 验证。
 */
internal class EpubImageLoader(private val archive: EpubArchive) {
    private companion object {
        const val IMAGE_CACHE_BYTES = 2 * 1024 * 1024
    }

    private data class ImageKey(val path: String, val width: Int, val height: Int, val maxPixels: Int)

    private var images: LruCache<ImageKey, Bitmap>? = null

    fun decode(path: String, width: Int, height: Int, maxPixels: Int): Bitmap? {
        val key = ImageKey(path, width.coerceAtLeast(1), height.coerceAtLeast(1), maxPixels)
        cache().get(key)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        archive.openStream(path)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        checkInterrupted()
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = epubImageSampleSize(bounds.outWidth, bounds.outHeight, key.width, key.height, maxPixels)
        }
        val bitmap = archive.openStream(path)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        checkInterrupted()
        if (bitmap.allocationByteCount <= IMAGE_CACHE_BYTES) cache().put(key, bitmap)
        return bitmap
    }

    fun clear() {
        images?.evictAll()
        images = null
    }

    private fun cache(): LruCache<ImageKey, Bitmap> = images ?: object : LruCache<ImageKey, Bitmap>(IMAGE_CACHE_BYTES) {
        override fun sizeOf(key: ImageKey, value: Bitmap) = value.allocationByteCount
    }.also { images = it }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) {
            throw CancellationException("EPUB decode cancelled")
        }
    }
}
