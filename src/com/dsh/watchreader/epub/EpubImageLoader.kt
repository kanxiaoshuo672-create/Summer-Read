package com.dsh.watchreader.epub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.epubImageSampleSize
import java.util.concurrent.CancellationException

/**
 * EPUB 图片解码与有界 LRU 缓存。
 *
 * EpubArchive 只负责 ZIP entry/流生命周期；这里负责采样、解码和缓存，避免容器
 * 同时承担两种职责。真实 Bitmap 解码依赖 Android，缺失资源与采样决策仍可在
 * host JVM 验证。
 *
 * 小图一次性读入 byte[] 后解码两次（尺寸探测 + 实际解码），避免同一个 ZIP entry
 * 被 inflate 两遍；超过阈值的图仍走流式，避免大图把堆撑爆。
 */
internal class EpubImageLoader(private val archive: EpubArchive) {
    private companion object {
        const val TAG = "EpubImage"
        const val IMAGE_CACHE_BYTES = 2 * 1024 * 1024
        const val MAX_BUFFERED_IMAGE_BYTES = 4L * 1024 * 1024
    }

    private data class ImageKey(val path: String, val width: Int, val height: Int, val maxPixels: Int)

    private var images: LruCache<ImageKey, Bitmap>? = null

    @Synchronized
    fun decode(path: String, width: Int, height: Int, maxPixels: Int): Bitmap? {
        val key = ImageKey(path, width.coerceAtLeast(1), height.coerceAtLeast(1), maxPixels)
        cache().get(key)?.let { return it }
        // 解码失败不能杀掉阅读进程：OOM 时清空图片缓存、按缺图降级；取消异常照常
        // 透传，避免把“用户切书/退出”误判成图片损坏。
        val bitmap = ImageDecodeSafety.run(TAG) {
            val size = archive.size(path)
            val decoded = if (size in 1..MAX_BUFFERED_IMAGE_BYTES) {
                decodeFromBytes(key)
            } else {
                decodeFromStream(key)
            }
            checkInterrupted()
            if (decoded != null && decoded.allocationByteCount <= IMAGE_CACHE_BYTES) cache().put(key, decoded)
            decoded
        }
        if (bitmap == null) evictAll()
        return bitmap
    }

    private fun decodeFromBytes(key: ImageKey): Bitmap? {
        val bytes = archive.read(key.path) ?: return null
        checkInterrupted()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        checkInterrupted()
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = epubImageSampleSize(bounds.outWidth, bounds.outHeight, key.width, key.height, key.maxPixels)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun decodeFromStream(key: ImageKey): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // inJustDecodeBounds 模式下 decodeStream 按设计返回 null，只填写 outWidth/outHeight。
        // 这里不能用它的返回值判断流是否打开成功，否则每次都会提前 return，所有图片
        // 退化成占位块；流打不开时 bounds 保持 0，由下面的尺寸检查兜底。
        archive.openStream(key.path)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        checkInterrupted()
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = epubImageSampleSize(bounds.outWidth, bounds.outHeight, key.width, key.height, key.maxPixels)
        }
        return archive.openStream(key.path)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    @Synchronized
    fun clear() {
        evictAll()
        images = null
    }

    /** OOM 后主动腾出 2 MiB 缓存；后续图片重新解码，而不是继续撞内存上限。 */
    @Synchronized
    private fun evictAll() {
        images?.evictAll()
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

/**
 * 图片解码的安全边界：只吞 [OutOfMemoryError]，其余异常交给调用方；取消异常必须
 * 透传。独立成对象是为了在 Host JVM 上也能用假解码器验证降级行为。
 */
internal object ImageDecodeSafety {
    fun <T> run(tag: String, block: () -> T?): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (oom: OutOfMemoryError) {
            AppLog.w(tag, "image decode out of memory; falling back to placeholder")
            null
        }
}
