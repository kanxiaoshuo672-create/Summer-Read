package com.dsh.watchreader.reading.txt

import android.graphics.Bitmap
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.engine.PositionMapper
import java.io.Closeable
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 阅读引擎在“真正排版阅读”时发出的章节提示；搜索不会触发预加载。 */
internal interface TxtReadingHint {
    fun onReadingChapter(index: Int)
}

/**
 * 新的流式 TXT Book 实现。
 *
 * 只持有章节索引、有界 LRU 和规范化文件的随机读取入口；正文长度不再影响
 * 常驻内存。旧 [com.dsh.watchreader.reading.TxtBook] 保留作为对照与回退。
 */
internal class StreamingTxtBook @JvmOverloads constructor(
    private val file: File,
    private val cacheConfig: TxtCacheConfig = TxtCacheConfig(),
    private val chapterCharLimit: () -> Int = { Limits.TXT_CHAPTER_CHARS_DEFAULT },
) : Book, TxtReadingHint, Closeable {
    private val closed = AtomicBoolean(false)
    private val artifacts = TxtArtifactStore.load(file)
    private val index = artifacts.index
    private val store = TxtNormalizedStore(artifacts.body, index)
    private val reader = TxtChapterReader(store)
    private val cache = TxtChapterCache(cacheConfig)
    private val appliedChapterLimit = AtomicInteger(Int.MIN_VALUE)
    private val chapterLimitLock = Any()
    private val title = file.name.let { name ->
        val extension = name.lastIndexOf('.')
        if (extension > 0) name.substring(0, extension) else name
    }

    override fun title(): String = title

    override fun author(): String = index.author

    override fun format(): String = "TXT"

    override fun file(): File = file

    override fun chapterCount(): Int = index.chapters.size

    override fun chapterTitle(index: Int): String =
        this.index.chapters[index.coerceIn(this.index.chapters.indices)].title

    override fun chapter(index: Int): Chapter {
        check(!closed.get()) { "TXT book already closed" }
        val clamped = index.coerceIn(0, chapterCount() - 1)
        while (true) {
            val limit = resolveChapterLimit()
            val chapter = try {
                cache.get(clamped) { reader.read(clamped, limit) }
            } catch (cancelled: CancellationException) {
                // 阈值变化会清空 SingleFlight；这不是调用方取消，重新按新阈值读取。
                if (Thread.currentThread().isInterrupted) throw cancelled
                continue
            }
            // 设置变化可能发生在前台读取或后台预加载进行中；确认本次结果仍是
            // 当前阈值下产生，避免把上一个阈值的缓存条目交回排版层。
            if (resolveChapterLimit() == limit) return chapter
        }
    }

    override fun image(path: String?, targetWidth: Int): Bitmap? = null

    override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int {
        if (index.totalSourceChars <= 0 || index.chapters.isEmpty()) return 0
        val chapter = index.chapters[chapterIndex.coerceIn(index.chapters.indices)]
        val chars = chapter.visibleChars.takeIf { it > 0 } ?: chapterChars.coerceAtLeast(0)
        val ratio = PositionMapper.ratio(charOffset, chars)
        val weight = (chapter.sourceCharEnd - chapter.sourceCharStart).toLong()
        return PositionMapper.percent(
            chapter.sourceCharStart.toLong(), weight, ratio, index.totalSourceChars.toLong(),
        )
    }

    override fun charCount(): Long = index.totalCharCount

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cache.close()
    }

    override fun onReadingChapter(index: Int) {
        if (closed.get() || this.index.chapters.isEmpty()) return
        val clamped = index.coerceIn(this.index.chapters.indices)
        val limit = resolveChapterLimit()
        cache.markCurrent(clamped)
        val keys = ArrayList<Int>()
        for (distance in 1..cacheConfig.preloadRadius) {
            if (clamped - distance >= 0) keys.add(clamped - distance)
            if (clamped + distance < this.index.chapters.size) keys.add(clamped + distance)
        }
        if (keys.isEmpty()) return
        try {
            cache.prefetch(keys, ::fitsCache) { reader.read(it, limit) }
        } catch (_: Exception) {
            // 后台预加载失败不能影响当前章节读取。
        } catch (_: OutOfMemoryError) {
            // 低内存设备只放弃预加载，当前章节仍需继续。
        }
    }

    internal fun charsetName(): String = index.charsetLabel

    /** 测试/诊断：章内可见字符数（UTF-16 code unit）。 */
    internal fun visibleChars(index: Int): Int =
        this.index.chapters[index.coerceIn(this.index.chapters.indices)].visibleChars

    /** 测试/诊断：章节在源文中的半开区间，沿用旧 TxtBook 的字符串坐标口径。 */
    internal fun rawRange(index: Int): IntRange {
        val chapter = this.index.chapters[index.coerceIn(this.index.chapters.indices)]
        return chapter.sourceCharStart until chapter.sourceCharEnd
    }

    internal fun cachedKeys(): Set<Int> = cache.cachedKeys()

    internal fun cachedBytes(): Long = cache.cachedBytes()

    internal fun readChars(startChar: Int, maxChars: Int): String = store.readChars(startChar, maxChars)

    internal fun readChapterChars(chapterIndex: Int, offset: Int, maxChars: Int): String =
        store.readChapterChars(chapterIndex, offset, maxChars)

    /**
     * 取当前设置阈值；变化时清空旧阈值下的章节缓存和预加载。返回本次读取应使用
     * 的阈值，调用方读取完成后还会再确认一次。
     */
    private fun resolveChapterLimit(): Int {
        val requested = chapterCharLimit().coerceIn(1, Limits.MAX_CHAPTER_CHARS)
        if (requested == appliedChapterLimit.get()) return requested
        synchronized(chapterLimitLock) {
            if (requested != appliedChapterLimit.get()) {
                appliedChapterLimit.set(requested)
                cache.clear()
            }
        }
        return requested
    }

    /**
     * 预加载前的粗筛。索引只记录可见字数，不记录 Block 数；这里按至少一个 Block
     * 估算，真正的“单章上限”仍由 TxtChapterCache 在读完章节后按实际 Block 数判断。
     */
    private fun fitsCache(chapterIndex: Int): Boolean {
        val chapter = index.chapters.getOrNull(chapterIndex) ?: return false
        val estimate = TxtChapterCache.estimateBytes(
            titleChars = chapter.title.length,
            textChars = chapter.visibleChars.toLong(),
            blockCount = 1,
        )
        return estimate <= cacheConfig.maxChapterBytes
    }
}
