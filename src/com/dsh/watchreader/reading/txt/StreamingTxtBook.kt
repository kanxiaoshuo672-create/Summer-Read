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

/** 阅读引擎在“真正排版阅读”时发出的章节提示；搜索不会触发预加载。 */
internal interface TxtReadingHint {
    fun onReadingChapter(index: Int)
}

/**
 * 新的流式 TXT Book 实现。
 *
 * 只持有章节索引、有界 LRU 和规范化文件的随机读取入口；正文长度不再影响
 * 常驻内存。旧 [com.dsh.watchreader.reading.TxtBook] 保留作为对照与回退。
 *
 * 展示章节可以多于索引里的物理章节：按设置阈值把超长章节拆成连续的“第一段”
 * （原标题）、“第二段”……。持久化仍使用物理章节下标和整章可见偏移，旧进度、
 * 书签和备份无需迁移。
 */
internal class StreamingTxtBook @JvmOverloads constructor(
    private val file: File,
    private val cacheConfig: TxtCacheConfig = TxtCacheConfig(),
    private val chapterCharLimit: () -> Int = { Limits.TXT_CHAPTER_CHARS_DEFAULT },
) : Book, TxtReadingHint, Closeable {
    private val closed = AtomicBoolean(false)
    private val artifacts = TxtArtifactStore.load(file)
    private val index = artifacts.index
    private val volumeCountCache = index.chapters.count { it.volumeHeader }
    private val store = TxtNormalizedStore(artifacts.body, index)
    private val reader = TxtChapterReader(store)
    private val boundsBuilder = TxtPartBoundsBuilder(store)
    private val cache = TxtChapterCache(cacheConfig)
    private val sectionLock = Any()
    @Volatile private var sections: TxtChapterSections? = null
    private val boundsLock = Any()
    private val boundsCache = object : LinkedHashMap<Int, TxtPartBounds>(BOUNDS_CACHE_SIZE, 0.75f, true) {}
    private val title = file.name.let { name ->
        val extension = name.lastIndexOf('.')
        if (extension > 0) name.substring(0, extension) else name
    }

    override fun title(): String = title

    override fun author(): String = index.author

    override fun format(): String = "TXT"

    override fun file(): File = file

    override fun chapterCount(): Int = currentSections().total

    override fun chapterTitle(index: Int): String {
        val state = currentSections()
        val section = state.locate(index.coerceIn(0, state.total - 1))
        val meta = this.index.chapters[section.physical]
        return TxtChapterSections.sectionTitle(meta.title, section.part)
    }

    override fun isVolumeHeader(index: Int): Boolean {
        val state = currentSections()
        if (state.total <= 0) return false
        val section = state.locate(index.coerceIn(0, state.total - 1))
        return section.part == 0 && this.index.chapters[section.physical].volumeHeader
    }

    override fun chapterVolumeIndex(index: Int): Int {
        val state = currentSections()
        if (state.total <= 0) return -1
        val section = state.locate(index.coerceIn(0, state.total - 1))
        return this.index.chapters[section.physical].volumeIndex
    }

    override fun volumeCount(): Int = volumeCountCache

    override fun canonicalChapterCount(): Int = index.chapters.size

    override fun canonicalChapterTitle(index: Int): String =
        this.index.chapters[index.coerceIn(this.index.chapters.indices)].title

    override fun canonicalChapterChars(index: Int): Int =
        this.index.chapters[index.coerceIn(this.index.chapters.indices)].visibleChars

    override fun chapter(index: Int): Chapter {
        check(!closed.get()) { "TXT book already closed" }
        while (true) {
            val state = currentSections()
            val clamped = index.coerceIn(0, state.total - 1)
            val section = state.locate(clamped)
            val limit = state.limit
            val chapter = try {
                cache.get(clamped) { loadSection(section, limit) }
            } catch (cancelled: CancellationException) {
                // 阈值变化会清空 SingleFlight；这不是调用方取消，重新按新阈值读取。
                if (Thread.currentThread().isInterrupted) throw cancelled
                continue
            }
            // 设置变化可能发生在前台读取或后台预加载进行中；确认本次结果仍是
            // 当前阈值下产生，避免把上一个阈值的缓存条目交回排版层。
            if (currentSections().limit == limit) return chapter
        }
    }

    override fun image(path: String?, targetWidth: Int): Bitmap? = null

    override fun toCanonicalPosition(chapter: Int, offset: Int): Pair<Int, Int> =
        toCanonicalPosition(chapter, offset, currentSections().limit)

    override fun toCanonicalPosition(chapter: Int, offset: Int, chapterLimit: Int): Pair<Int, Int> {
        val state = sectionsFor(chapterLimit)
        val section = state.locate(chapter.coerceIn(0, state.total - 1))
        val meta = index.chapters[section.physical]
        val partStart = partVisibleStart(section.physical, section.part, state.limit).toLong()
        val within = partStart + offset.coerceAtLeast(0).toLong()
        return section.physical to within.coerceIn(0L, meta.visibleChars.toLong()).toInt()
    }

    override fun toDisplayPosition(chapter: Int, offset: Int): Pair<Int, Int> =
        toDisplayPosition(chapter, offset, currentSections().limit)

    override fun toDisplayPosition(chapter: Int, offset: Int, chapterLimit: Int): Pair<Int, Int> {
        val state = sectionsFor(chapterLimit)
        val physical = chapter.coerceIn(0, index.chapters.size - 1)
        val meta = index.chapters[physical]
        val within = offset.coerceIn(0, meta.visibleChars.coerceAtLeast(0))
        val part = locatePart(physical, within, state.limit, state.parts(physical))
        val local = within - partVisibleStart(physical, part, state.limit)
        return state.firstVirtual(physical) + part to local
    }

    override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int {
        if (index.totalSourceChars <= 0 || index.chapters.isEmpty()) return 0
        val state = currentSections()
        val section = state.locate(chapterIndex.coerceIn(0, state.total - 1))
        val meta = index.chapters[section.physical]
        val within = partVisibleStart(section.physical, section.part, state.limit).toLong() +
            charOffset.coerceAtLeast(0).toLong()
        val chars = meta.visibleChars.coerceAtLeast(0)
        val ratio = if (chars > 0) within.coerceIn(0L, chars.toLong()).toDouble() / chars.toDouble() else 0.0
        val weight = (meta.sourceCharEnd - meta.sourceCharStart).toLong()
        return PositionMapper.percent(
            meta.sourceCharStart.toLong(), weight, ratio, index.totalSourceChars.toLong(),
        )
    }

    override fun charCount(): Long = index.totalCharCount

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(sectionLock) {
            sections = null
            synchronized(boundsLock) { boundsCache.clear() }
            cache.close()
        }
    }

    override fun onReadingChapter(index: Int) {
        if (closed.get()) return
        val state = currentSections()
        if (state.total <= 0) return
        val clamped = index.coerceIn(0, state.total - 1)
        cache.markCurrent(clamped)
        val keys = ArrayList<Int>()
        for (distance in 1..cacheConfig.preloadRadius) {
            if (clamped - distance >= 0) keys.add(clamped - distance)
            if (clamped + distance < state.total) keys.add(clamped + distance)
        }
        if (keys.isEmpty()) return
        try {
            cache.prefetch(keys, ::fitsCache) { virtual ->
                loadSection(state.locate(virtual), state.limit)
            }
        } catch (_: Exception) {
            // 后台预加载失败不能影响当前章节读取。
        } catch (_: OutOfMemoryError) {
            // 低内存设备只放弃预加载，当前章节仍需继续。
        }
    }

    internal fun charsetName(): String = index.charsetLabel

    /** 测试/诊断：当前展示章节的可见字符数（UTF-16 code unit）。 */
    internal fun visibleChars(index: Int): Int {
        val state = currentSections()
        val section = state.locate(index.coerceIn(0, state.total - 1))
        return sectionChars(section.physical, section.part, state.limit)
    }

    /** 测试/诊断：物理章节在源文中的半开区间，沿用旧 TxtBook 的字符串坐标口径。 */
    internal fun rawRange(index: Int): IntRange {
        val chapter = this.index.chapters[index.coerceIn(this.index.chapters.indices)]
        return chapter.sourceCharStart until chapter.sourceCharEnd
    }

    internal fun cachedKeys(): Set<Int> = cache.cachedKeys()

    internal fun cachedBytes(): Long = cache.cachedBytes()

    internal fun readChars(startChar: Int, maxChars: Int): String = store.readChars(startChar, maxChars)

    internal fun readChapterChars(chapterIndex: Int, offset: Int, maxChars: Int): String =
        store.readChapterChars(chapterIndex, offset, maxChars)

    /** 读取某个展示章节；缓存和预加载都只拿到当前阈值下解析出的段。 */
    private fun loadSection(section: TxtSectionRef, limit: Int): Chapter {
        val meta = index.chapters[section.physical]
        val multiple = meta.visibleChars > limit
        val rawStart = if (section.part == 0 || !multiple) 0 else {
            partBounds(section.physical, limit).rawStart(section.part)
        }
        val chars = sectionChars(section.physical, section.part, limit)
        val weight = if (meta.visibleChars > 0) {
            val sourceWeight = (meta.sourceCharEnd - meta.sourceCharStart).toLong()
            (sourceWeight * chars / meta.visibleChars).toInt()
        } else {
            0
        }
        return reader.readPart(
            section.physical,
            TxtChapterSections.sectionTitle(meta.title, section.part),
            rawStart,
            chars,
            weight,
        )
    }

    /**
     * 只给需要映射到后续段的章节建立一次段起点表；首段不需要扫描。
     * 缓存按物理章节保存，并在阈值变化时整体清空。
     */
    private fun partBounds(physical: Int, limit: Int): TxtPartBounds {
        synchronized(boundsLock) {
            boundsCache[physical]?.takeIf { it.limit == limit }?.let { return it }
        }
        val built = boundsBuilder.build(physical, index.chapters[physical], limit)
        synchronized(boundsLock) {
            boundsCache[physical] = built
            val iterator = boundsCache.entries.iterator()
            while (boundsCache.size > BOUNDS_CACHE_SIZE && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        return built
    }

    private fun sectionChars(physical: Int, part: Int, limit: Int): Int {
        val meta = index.chapters[physical]
        val total = meta.visibleChars.coerceAtLeast(0)
        if (total <= limit) return total
        val bounds = partBounds(physical, limit)
        val start = bounds.visibleStart(part)
        val end = if (part + 1 < bounds.partCount()) bounds.visibleStart(part + 1) else total
        return (end - start).coerceAtLeast(0)
    }

    /** Canonical offset where a display part begins; doesn't scan for single-part chapters. */
    private fun partVisibleStart(physical: Int, part: Int, limit: Int): Int {
        if (part <= 0) return 0
        if (index.chapters[physical].visibleChars <= limit) return 0
        return partBounds(physical, limit).visibleStart(part)
    }

    /** Binary search because surrogate-safe boundaries can differ by one code unit from part * limit. */
    private fun locatePart(physical: Int, offset: Int, limit: Int, parts: Int): Int {
        if (parts <= 1) return 0
        val bounds = partBounds(physical, limit)
        var low = 0
        var high = parts - 1
        var found = 0
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (bounds.visibleStart(middle) <= offset) {
                found = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        return found
    }

    /**
     * 取当前设置的展示分段；阈值变化时清空旧阈值下的章节缓存、预加载和段起点表。
     * 调用方读取完成后还会再确认一次阈值，避免把旧阈值结果交回排版层。
     */
    private fun currentSections(): TxtChapterSections {
        val requested = chapterCharLimit().coerceIn(1, Limits.MAX_CHAPTER_CHARS)
        val current = sections
        if (current != null && current.limit == requested) return current
        synchronized(sectionLock) {
            val again = sections
            if (again != null && again.limit == requested) return again
            if (again != null) {
                cache.clear()
                synchronized(boundsLock) { boundsCache.clear() }
            }
            val created = TxtChapterSections.build(index.chapters, requested)
            sections = created
            return created
        }
    }

    /** 用于阈值切换时比较新旧两套展示坐标；不改变当前缓存状态。 */
    private fun sectionsFor(limit: Int): TxtChapterSections {
        val requested = limit.coerceIn(1, Limits.MAX_CHAPTER_CHARS)
        val current = sections
        if (current != null && current.limit == requested) return current
        return TxtChapterSections.build(index.chapters, requested)
    }

    /**
     * 预加载前的粗筛。索引只记录可见字数，不记录 Block 数；这里按至少一个 Block
     * 估算，真正的“单章上限”仍由 TxtChapterCache 在读完章节后按实际 Block 数判断。
     */
    private fun fitsCache(virtual: Int): Boolean {
        val state = currentSections()
        if (virtual !in 0 until state.total) return false
        val section = state.locate(virtual)
        val meta = index.chapters[section.physical]
        val title = TxtChapterSections.sectionTitle(meta.title, section.part)
        val estimate = TxtChapterCache.estimateBytes(
            titleChars = title.length,
            textChars = sectionChars(section.physical, section.part, state.limit).toLong(),
            blockCount = 1,
        )
        return estimate <= cacheConfig.maxChapterBytes
    }

    private companion object {
        const val BOUNDS_CACHE_SIZE = 4
    }
}
