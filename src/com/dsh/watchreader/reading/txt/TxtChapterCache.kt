package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.Chapter
import com.dsh.watchreader.reading.SingleFlight
import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class TxtCacheConfig(
    val maxEntries: Int = 3,
    val maxTotalBytes: Long = 2L * 1024L * 1024L,
    val maxChapterBytes: Long = 720L * 1024L,
    val preloadRadius: Int = 1,
) {
    init {
        require(maxEntries >= 1) { "maxEntries must be positive" }
        require(maxTotalBytes > 0L && maxChapterBytes > 0L) { "cache byte limits must be positive" }
        require(maxChapterBytes <= maxTotalBytes) { "maxChapterBytes cannot exceed maxTotalBytes" }
        require(preloadRadius in 0..2) { "preloadRadius must be 0..2" }
    }
}

/**
 * 有界章节 LRU。当前阅读章节永不作为淘汰对象；章节字节超限则不进入缓存。
 *
 * 同一章节的并发请求由 SingleFlight 合并；预加载使用独立单线程，结果只写缓存，
 * 不会改变“当前阅读章节”。预加载任务用 generation 取消过期请求。
 */
internal class TxtChapterCache(
    val config: TxtCacheConfig,
) : Closeable {
    private class Entry(val chapter: Chapter, val bytes: Long)

    private val entries = object : LinkedHashMap<Int, Entry>(8, 0.75f, true) {}
    private val inFlight = SingleFlight<Int, Chapter>()
    private val closed = AtomicBoolean(false)
    private var totalBytes = 0L
    private var currentKey = -1
    private val generation = AtomicLong()

    private val prefetcher = ThreadPoolExecutor(
        1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(1),
        { runnable ->
            Thread(runnable, "txt-preload").apply { isDaemon = true }
        },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )

    fun markCurrent(key: Int) {
        synchronized(entries) { currentKey = key }
    }

    fun get(key: Int, loader: () -> Chapter): Chapter {
        check(!closed.get()) { "TXT cache closed" }
        synchronized(entries) { entries[key] }?.let { return it.chapter }
        return inFlight.run(key) {
            check(!closed.get()) { "TXT cache closed" }
            synchronized(entries) { entries[key] }?.let { return@run it.chapter }
            val chapter = loader()
            put(key, chapter)
            chapter
        }
    }

    /** 后台加载相邻章节；不从调用线程读取，也不占用当前章节保护位。 */
    fun prefetch(keys: List<Int>, canPrefetch: (Int) -> Boolean, loader: (Int) -> Chapter) {
        if (closed.get() || config.preloadRadius <= 0 || keys.isEmpty()) return
        val request = generation.incrementAndGet()
        try {
            prefetcher.execute {
                for (key in keys) {
                    if (closed.get() || generation.get() != request) return@execute
                    if (!canPrefetch(key)) continue
                    try {
                        if (cached(key)) continue
                        inFlight.run(key) {
                            if (closed.get() || generation.get() != request) throw java.util.concurrent.CancellationException(
                                "TXT preload cancelled",
                            )
                            loader(key).also { chapter ->
                                if (!closed.get()) put(key, chapter)
                            }
                        }
                    } catch (_: Exception) {
                        // 预加载失败不能影响当前章节；下一次按需读取会重试。
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // 缓存关闭时任务会被拒绝，忽略即可。
        } catch (_: OutOfMemoryError) {
            // 线程创建失败时只放弃预加载，不能影响主阅读路径。
        }
    }

    fun cachedKeys(): Set<Int> = synchronized(entries) { entries.keys.toSet() }

    fun cachedBytes(): Long = synchronized(entries) { totalBytes }

    fun evictForTest(key: Int) {
        synchronized(entries) {
            entries.remove(key)?.let { totalBytes -= it.bytes }
        }
    }

    fun clear() {
        generation.incrementAndGet()
        synchronized(entries) {
            entries.clear()
            totalBytes = 0L
        }
        inFlight.clear()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        generation.incrementAndGet()
        prefetcher.shutdownNow()
        synchronized(entries) {
            entries.clear()
            totalBytes = 0L
            currentKey = -1
        }
        inFlight.clear()
    }

    private fun put(key: Int, chapter: Chapter) {
        val bytes = estimateBytes(chapter)
        if (bytes > config.maxChapterBytes) return
        synchronized(entries) {
            entries.remove(key)?.let { totalBytes -= it.bytes }
            entries[key] = Entry(chapter, bytes)
            totalBytes += bytes
            evictLocked()
        }
    }

    private fun evictLocked() {
        while (entries.size > config.maxEntries || totalBytes > config.maxTotalBytes) {
            val iterator = entries.entries.iterator()
            var removed = false
            while (iterator.hasNext()) {
                val candidate = iterator.next()
                if (candidate.key == currentKey) continue
                iterator.remove()
                totalBytes -= candidate.value.bytes
                removed = true
                break
            }
            if (!removed) break
        }
    }

    private fun cached(key: Int): Boolean = synchronized(entries) { entries.containsKey(key) }

    private fun estimateBytes(chapter: Chapter): Long {
        var bytes = ENTRY_OVERHEAD + (chapter.title?.length ?: 0) * 2L
        bytes += chapter.chars * 2L
        bytes += chapter.blocks.size * BLOCK_OVERHEAD
        return bytes
    }

    private companion object {
        const val ENTRY_OVERHEAD = 128L
        const val BLOCK_OVERHEAD = 64L
    }
}
