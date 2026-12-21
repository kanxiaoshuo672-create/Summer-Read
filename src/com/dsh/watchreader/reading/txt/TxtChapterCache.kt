package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.Chapter
import com.dsh.watchreader.reading.SingleFlight
import java.io.Closeable
import java.util.concurrent.CancellationException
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
 * 有界章节 LRU。当前阅读章节永不作为淘汰对象；章节估算字节超限则不进入缓存。
 *
 * 同一章节的并发请求由 SingleFlight 合并；预加载使用单独一个守护线程，结果只写
 * 缓存，不会改变“当前阅读章节”。预加载请求按 generation 合并到最新一组，旧的
 * 读取被中断后不再写缓存；如果前台正好在等同一次预加载，预加载取消会转成一次
 * 前台重试，不会把取消暴露给当前章节。
 *
 * 字节数是保守估算值（章节对象、Block、字符串和 HashMap 开销），不是 JVM/ART
 * 的真实堆占用统计，只用于限制缓存规模。
 */
internal class TxtChapterCache(
    val config: TxtCacheConfig,
) : Closeable {
    private class Entry(val chapter: Chapter, val bytes: Long)

    private class PrefetchRequest(
        val generation: Long,
        val keys: List<Int>,
        val canPrefetch: (Int) -> Boolean,
        val loader: (Int) -> Chapter,
    )

    private class PrefetchCancelledException : CancellationException("TXT preload cancelled")

    private val entries = object : LinkedHashMap<Int, Entry>(8, 0.75f, true) {}
    private val inFlight = SingleFlight<Int, Chapter>()
    private val closed = AtomicBoolean(false)
    private val epoch = AtomicLong()
    private var totalBytes = 0L
    private var currentKey = -1

    private val lifecycleLock = Any()
    private val prefetchLock = Any()
    private val prefetchGeneration = AtomicLong()
    private var prefetchWorker: Thread? = null
    private var pendingPrefetch: PrefetchRequest? = null

    fun markCurrent(key: Int) {
        if (closed.get()) return
        synchronized(entries) {
            if (!closed.get()) currentKey = key
        }
    }

    fun get(key: Int, loader: () -> Chapter): Chapter {
        checkOpen()
        synchronized(entries) { entries[key] }?.let { return it.chapter }
        while (true) {
            try {
                return inFlight.run(key) {
                    checkOpen()
                    synchronized(entries) { entries[key] }?.let { return@run it.chapter }
                    val startEpoch = epoch.get()
                    val chapter = loader()
                    put(key, chapter, startEpoch)
                    chapter
                }
            } catch (cancelled: PrefetchCancelledException) {
                checkOpen()
                synchronized(entries) { entries[key] }?.let { return it.chapter }
                if (Thread.currentThread().isInterrupted) throw cancelled
            }
        }
    }

    /**
     * 后台加载相邻章节；不从调用线程读取，也不占用当前章节保护位。
     *
     * 每次调用都会废弃旧 generation；真正后台最多只有一个线程，排队请求只保留
     * 最新一组。调用方不在阅读线程上等待预加载完成。
     */
    fun prefetch(keys: List<Int>, canPrefetch: (Int) -> Boolean, loader: (Int) -> Chapter) {
        if (closed.get() || config.preloadRadius <= 0) return
        synchronized(lifecycleLock) {
            if (closed.get()) return
            val requestGeneration = prefetchGeneration.incrementAndGet()
            if (keys.isEmpty()) {
                cancelPrefetchLocked()
                return
            }
            val request = PrefetchRequest(requestGeneration, keys.toList(), canPrefetch, loader)
            synchronized(prefetchLock) {
                pendingPrefetch = request
                if (prefetchWorker == null) startPrefetchWorkerLocked()
                prefetchWorker?.let { worker ->
                    if (worker !== Thread.currentThread()) worker.interrupt()
                }
            }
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
        synchronized(lifecycleLock) {
            if (closed.get()) return
            epoch.incrementAndGet()
            cancelPrefetchLocked()
            inFlight.clear()
            synchronized(entries) {
                entries.clear()
                totalBytes = 0L
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lifecycleLock) {
            epoch.incrementAndGet()
            cancelPrefetchLocked()
            inFlight.clear()
            synchronized(entries) {
                entries.clear()
                totalBytes = 0L
                currentKey = -1
            }
        }
    }

    private fun startPrefetchWorkerLocked() {
        val worker = Thread({ runPrefetchLoop() }, "txt-preload").apply { isDaemon = true }
        prefetchWorker = worker
        try {
            worker.start()
        } catch (_: Exception) {
            prefetchWorker = null
            pendingPrefetch = null
        } catch (_: OutOfMemoryError) {
            prefetchWorker = null
            pendingPrefetch = null
        }
    }

    /** 必须在 lifecycleLock 内调用；prefetchLock 保护 pending 和 worker 字段。 */
    private fun cancelPrefetchLocked() {
        prefetchGeneration.incrementAndGet()
        synchronized(prefetchLock) {
            pendingPrefetch = null
            prefetchWorker?.let { worker ->
                if (worker !== Thread.currentThread()) worker.interrupt()
            }
        }
    }

    private fun runPrefetchLoop() {
        try {
            while (true) {
                val request = synchronized(prefetchLock) {
                    val next = pendingPrefetch
                    if (next == null) {
                        if (prefetchWorker === Thread.currentThread()) prefetchWorker = null
                    } else {
                        pendingPrefetch = null
                    }
                    next
                }
                if (request == null) return
                Thread.interrupted()
                runPrefetchRequest(request)
            }
        } catch (_: OutOfMemoryError) {
            abandonPrefetchWorker()
        } catch (_: Throwable) {
            abandonPrefetchWorker()
        }
    }

    private fun abandonPrefetchWorker() {
        synchronized(prefetchLock) {
            if (prefetchWorker === Thread.currentThread()) {
                prefetchWorker = null
                pendingPrefetch = null
            }
        }
    }

    private fun runPrefetchRequest(request: PrefetchRequest) {
        for (key in request.keys) {
            if (isStale(request)) return
            if (!canPrefetchSafely(request, key)) continue
            if (synchronized(entries) { entries.containsKey(key) }) continue
            try {
                inFlight.run(key) { loadPrefetched(request, key) }
            } catch (_: PrefetchCancelledException) {
                // 过期请求只放弃，不把取消传给前台；前台会自行重试。
            } catch (_: CancellationException) {
                // 预加载被取消/关闭，下一次按需读取会重新加载。
            } catch (_: Exception) {
                // 预加载失败不影响当前章节，下一次按需读取会重试。
            } catch (_: OutOfMemoryError) {
                return
            }
        }
    }

    private fun loadPrefetched(request: PrefetchRequest, key: Int): Chapter {
        if (isStale(request)) throw PrefetchCancelledException()
        synchronized(entries) { entries[key] }?.let { return it.chapter }
        if (isStale(request)) throw PrefetchCancelledException()
        val startEpoch = epoch.get()
        val chapter = try {
            request.loader(key)
        } catch (error: Exception) {
            // 预加载的失败或取消不能冒充前台读取失败；等待同一 SingleFlight 的
            // chapter() 会收到这个专用异常并改由自己重试。
            if (error is InterruptedException) Thread.currentThread().interrupt()
            throw PrefetchCancelledException()
        } catch (_: OutOfMemoryError) {
            // 低内存下后台预加载放弃，前台仍可自行重试或走错误处理。
            throw PrefetchCancelledException()
        }
        if (!isStale(request) && epoch.get() == startEpoch) put(key, chapter, startEpoch)
        return chapter
    }

    private fun canPrefetchSafely(request: PrefetchRequest, key: Int): Boolean =
        try {
            request.canPrefetch(key)
        } catch (_: Exception) {
            false
        } catch (_: OutOfMemoryError) {
            false
        }

    private fun isStale(request: PrefetchRequest): Boolean =
        closed.get() || prefetchGeneration.get() != request.generation

    private fun put(key: Int, chapter: Chapter, expectedEpoch: Long) {
        if (closed.get() || epoch.get() != expectedEpoch) return
        val bytes = estimateBytes(chapter)
        // 单章超限仍由调用方正常使用，只是不进入有界缓存。
        if (bytes > config.maxChapterBytes) return
        synchronized(entries) {
            if (closed.get() || epoch.get() != expectedEpoch) return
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

    private fun checkOpen() {
        check(!closed.get()) { "TXT cache closed" }
    }

    internal companion object {
        const val ENTRY_OVERHEAD = 224L
        const val TITLE_OVERHEAD = 48L
        const val BLOCK_OVERHEAD = 128L
        const val TEXT_OVERHEAD = 48L

        /**
         * 估算章节对象、Block、String 与哈希表节点的常驻字节数。Block 和 String
         * 的对象头按保守值计入，但仍不是 JVM/ART 的真实内存统计。
         */
        fun estimateBytes(chapter: Chapter): Long =
            estimateBytes(chapter.title?.length ?: 0, chapter.chars.coerceAtLeast(0).toLong(), chapter.blocks.size)

        fun estimateBytes(titleChars: Int, textChars: Long, blockCount: Int): Long {
            var bytes = ENTRY_OVERHEAD + TITLE_OVERHEAD + titleChars.toLong() * 2L
            bytes += textChars * 2L
            bytes += blockCount.toLong() * (BLOCK_OVERHEAD + TEXT_OVERHEAD)
            return bytes
        }
    }
}
