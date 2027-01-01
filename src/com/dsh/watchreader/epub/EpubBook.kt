package com.dsh.watchreader.epub

import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import android.graphics.Bitmap
import android.graphics.Typeface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.epub.EpubArchive
import com.dsh.watchreader.epub.EpubContentParser
import com.dsh.watchreader.epub.EpubCssParser
import com.dsh.watchreader.epub.EpubImageLoader
import com.dsh.watchreader.epub.EpubNavigation
import com.dsh.watchreader.epub.EpubPackage
import com.dsh.watchreader.epub.EpubPackageParser
import com.dsh.watchreader.epub.EpubPathResolver
import com.dsh.watchreader.epub.EpubTextCounter
import com.dsh.watchreader.engine.PositionMapper
import com.dsh.watchreader.reading.txt.TxtCacheConfig
import com.dsh.watchreader.reading.txt.TxtChapterCache
import java.util.concurrent.locks.ReentrantReadWriteLock

/** ReadingEngine hint: only the layout path should start EPUB preloading. */
internal interface EpubReadingHint {
    fun onReadingChapter(index: Int)
}

/** One internal EPUB navigation item; fragment stays separate from the spine index. */
internal data class EpubTocItem(
    val title: String,
    val chapter: Int,
    val fragment: String?,
)

/** EPUB2/3 协调器：容器 → OPF/spine → 目录 → 章节/图片/字数；具体解析在 epub 包。 */
open class EpubBook @Throws(IOException::class) constructor(private val file: File) : Book, EpubReadingHint {
    private class SpineItem(val href: String) {
        var title: String? = null
        var size = 0
        var bytesBefore = 0L
    }

    private val archive = EpubArchive(file)
    private val images = EpubImageLoader(archive)
    private var fontLoader: EpubFontLoader? = null
    private val content = EpubContentParser(
        archive = archive,
        onFontFace = { face -> fontLoader?.register(face) },
        checkCancelled = { checkChapterInterrupted() },
    )
    private val closed = AtomicBoolean(false)
    private val spine = mutableListOf<SpineItem>()
    private val spineByHref = HashMap<String, Int>()
    private lateinit var packageInfo: EpubPackage
    private var title = stripExtension(file.name)
    private var author = ""
    private var totalWeight = 0L

    // 复用 TXT 的有界缓存：LRU、SingleFlight、当前章保护、单守护线程预加载和
    // 关闭时取消都已在 TxtChapterCache 中实现，EPUB 只负责提供章节加载器。
    private val chapterCache = TxtChapterCache(
        TxtCacheConfig(
            maxEntries = CHAPTER_CACHE_SIZE,
            maxTotalBytes = CHAPTER_CACHE_BYTES,
            maxChapterBytes = MAX_CACHED_CHAPTER_BYTES,
            preloadRadius = PRELOAD_RADIUS,
        ),
    )
    private val chapterParses = AtomicInteger()
    private val readLock = ReentrantReadWriteLock()
    private val toc = mutableListOf<EpubTocItem>()

    internal fun imagePixelBudget(imageCount: Int): Int =
        minOf(MAX_IMAGE_PIXELS, maxOf(MIN_IMAGE_PIXELS, CHAPTER_IMAGE_PIXELS / imageCount.coerceAtLeast(1)))

    init {
        try {
            val parsed = EpubPackageParser.parse(archive, file)
            packageInfo = parsed
            if (parsed.spineSkipped > 0) {
                AppLog.w("EpubBook", "spine items missing from manifest=${parsed.spineSkipped}")
            }
            title = parsed.title
            author = parsed.author
            for (href in parsed.spineHrefs) spine.add(SpineItem(href))
            for (index in spine.indices) spineByHref[spine[index].href] = index
            val fontCache = file.parentFile?.let { File(it, ".epub-font-cache") }
            fontLoader = EpubFontLoader(
                archive = archive,
                encryption = parsed.encryption,
                uniqueIdentifier = parsed.uniqueIdentifier,
                cacheDirectory = fontCache,
            ).apply {
                for (item in parsed.fontItems) registerManifestFont(item.href, item.mediaType)
            }
            parseToc()
            loadWeights()
            if (spine.isEmpty()) throw IOException("这本 EPUB 没有正文")
        } catch (error: Throwable) {
            // 构造阶段任何失败都必须关闭已经打开的 ZipFile，否则书架扫描会长期占用文件句柄。
            close()
            throw error
        }
    }

    private fun parseToc() {
        val entries = ArrayList<EpubNavEntry>()
        val ncxPath = packageInfo.tocId?.let { packageInfo.manifest[it]?.href }
            ?: packageInfo.manifest.values.firstOrNull { "dtbncx" in it.mediaType }?.href
        if (ncxPath != null) parseNcx(ncxPath, entries)
        // EPUB3 常同时带 NCX 与 nav；NCX 只有部分条目时也要用 nav 补齐，不能整份跳过。
        val navPath = packageInfo.manifest.values.firstOrNull { EpubCssParser.hasWord(it.properties, "nav") }?.href
        if (navPath != null && navPath != ncxPath) parseNav(navPath, entries)
        val titles = HashMap<String, String>()
        for (entry in entries) {
            if (entry.reference.path !in titles) titles[entry.reference.path] = entry.title
        }
        val spineByHref = HashMap<String, Int>(spine.size)
        for (index in spine.indices) spineByHref[spine[index].href] = index
        for (item in spine) {
            item.title = titles[item.href]?.takeIf { it.isNotEmpty() }
        }
        val seen = HashSet<String>()
        for (entry in entries) {
            val chapter = spineByHref[entry.reference.path] ?: continue
            val fragment = entry.reference.fragment
            if (seen.add("$chapter\u0000${fragment.orEmpty()}")) {
                toc.add(EpubTocItem(entry.title, chapter, fragment))
            }
        }
    }

    private fun parseNcx(path: String, entries: MutableList<EpubNavEntry>) {
        val bytes = try {
            archive.read(path) ?: return
        } catch (error: Exception) {
            AppLog.d("EpubBook", "ncx unreadable ${AppLog.errorClass(error)}")
            return
        }
        try {
            entries.addAll(EpubNavigation.parseNcxEntries(ByteArrayInputStream(bytes), path))
        } catch (error: Exception) {
            AppLog.d("EpubBook", "ncx unavailable ${AppLog.errorClass(error)}")
        }
    }

    private fun parseNav(path: String, entries: MutableList<EpubNavEntry>) {
        val bytes = try {
            archive.read(path) ?: return
        } catch (error: Exception) {
            AppLog.d("EpubBook", "nav unreadable ${AppLog.errorClass(error)}")
            return
        }
        try {
            entries.addAll(EpubNavigation.parseNavEntries(ByteArrayInputStream(bytes), path))
        } catch (error: Exception) {
            AppLog.d("EpubBook", "nav unavailable ${AppLog.errorClass(error)}")
        }
    }

    /** Internal TOC used by TocView; empty falls back to one item per spine chapter. */
    internal fun tocItems(): List<EpubTocItem> = toc

    /**
     * Resolve a fragment without changing persisted chapter/offset coordinates.
     * Missing ids and broken chapters safely fall back to the chapter start.
     */
    internal fun anchorOffset(chapter: Int, fragment: String?): Int {
        if (fragment.isNullOrEmpty() || spine.isEmpty()) return 0
        val clamped = chapter.coerceIn(0, spine.lastIndex)
        return chapter(clamped).anchors[fragment]?.coerceAtLeast(0) ?: 0
    }

    private fun loadWeights() {
        // Long 累计：spine 很大时 Int 会在 bytesBefore 上溢出，进度就会突然回到 0。
        var accumulated = 0L
        for (item in spine) {
            val size = archive.size(item.href)
            item.size = if (size > 0) size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 4000
            item.bytesBefore = accumulated
            accumulated += item.size
        }
        totalWeight = maxOf(1L, accumulated)
    }

    override fun title(): String = title

    override fun author(): String = author

    override fun format(): String = "EPUB"

    override fun file(): File = file

    override fun chapterCount(): Int = spine.size

    internal fun chapterResourceExists(index: Int): Boolean {
        if (spine.isEmpty()) return false
        return withRead {
            val item = spine.getOrNull(index.coerceIn(0, spine.lastIndex)) ?: return@withRead false
            archive.has(item.href)
        }
    }

    override fun chapterTitle(index: Int): String {
        // spine 为空时 coerceIn(0, -1) 会抛异常；这里给出稳定标题而不是崩溃。
        if (spine.isEmpty()) return "第 1 节"
        val clamped = index.coerceIn(0, spine.lastIndex)
        return spine[clamped].title ?: "第 ${clamped + 1} 节"
    }

    override fun chapter(index: Int): Chapter {
        check(!closed.get()) { "EPUB archive already closed" }
        if (spine.isEmpty()) {
            return Chapter().apply { title = chapterTitle(index) }
        }
        val clamped = index.coerceIn(0, spine.lastIndex)
        return chapterCache.get(clamped) { loadChapter(clamped) }
    }

    private fun loadChapter(clamped: Int): Chapter {
        chapterParses.incrementAndGet()
        return parseChapter(clamped)
    }

    private fun parseChapter(clamped: Int): Chapter = withRead {
        val chapter = Chapter()
        chapter.title = chapterTitle(clamped)
        val item = spine[clamped]
        chapter.weight = item.size
        if (archive.has(item.href)) {
            try {
                // 两遍流式解析：本章 XHTML 各打开一次，不把整棵树或整份文件读进堆。
                val path = item.href
                content.parse(
                    { archive.openStream(path, MAX_CHAPTER_STREAM_BYTES) },
                    EpubPathResolver.directory(path),
                    chapter,
                    chapterIndex = clamped,
                )
                resolveLinks(chapter, clamped)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                checkChapterInterrupted()
                chapter.error = "本章内容无法解析"
                AppLog.w("EpubBook", "chapter parse failed index=$clamped ${AppLog.errorClass(error)}")
            }
        } else {
            // 缺资源不让整本书打不开，但也不能伪装成正常的空白章节。
            chapter.error = "章节资源缺失"
        }
        checkChapterInterrupted()
        chapter
    }

    private fun resolveLinks(chapter: Chapter, chapterIndex: Int) {
        if (chapter.links.isEmpty()) return
        val item = spine.getOrNull(chapterIndex) ?: return
        val baseDir = EpubPathResolver.directory(item.href)
        val resolved = ArrayList<EpubLinkSpan>(chapter.links.size)
        for (link in chapter.links) {
            val target = EpubLinkResolver.classify(
                href = link.href,
                baseDir = baseDir,
                currentHref = item.href,
                currentChapter = chapterIndex,
                spineByHref = spineByHref,
                noteref = link.noteref,
            )
            var kind = target.kind
            var footnoteTarget = target.footnoteTarget
            if ((kind == EpubLinkKind.SAME_CHAPTER || kind == EpubLinkKind.INTERNAL) &&
                target.targetFragment != null && target.targetChapter == chapterIndex &&
                target.targetFragment in chapter.footnotes
            ) {
                kind = EpubLinkKind.FOOTNOTE
                footnoteTarget = target.targetFragment
            }
            resolved.add(
                link.copy(
                    kind = kind,
                    targetChapter = target.targetChapter,
                    targetFragment = target.targetFragment,
                    footnoteTarget = footnoteTarget,
                ),
            )
        }
        chapter.links.clear()
        chapter.links.addAll(resolved)
    }

    /** 仅测试/诊断使用：统计真正进入解析的章节次数。 */
    internal fun chapterParseCount(): Int = chapterParses.get()

    override fun image(path: String?, targetWidth: Int): Bitmap? {
        return image(path ?: return null, targetWidth, Int.MAX_VALUE)
    }

    internal fun image(path: String, targetWidth: Int, targetHeight: Int, maxPixels: Int = MAX_IMAGE_PIXELS): Bitmap? =
        withRead {
            try {
                images.decode(path, targetWidth, targetHeight, maxPixels)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    /** Decodes an inline XHTML <svg>; failure becomes the normal image placeholder. */
    internal fun inlineImage(
        svgXml: String,
        baseDir: String,
        targetWidth: Int,
        targetHeight: Int,
        maxPixels: Int = MAX_IMAGE_PIXELS,
    ): Bitmap? = withRead {
        try {
            images.decodeInlineSvg(svgXml, baseDir, targetWidth, targetHeight, maxPixels)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Null means the chapter should keep the reader's system font. */
    internal fun fontTypeface(family: String?): Typeface? {
        if (family.isNullOrBlank() || closed.get()) return null
        return try {
            withRead { fontLoader?.typeface(family) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int {
        if (totalWeight <= 0L || spine.isEmpty()) return 0
        val index = maxOf(0, minOf(chapterIndex, spine.lastIndex))
        val item = spine[index]
        // 章内偏移与 BookSearch/ReaderChapterLayout 一样是 UTF-16 code unit；
        // 空章节不猜比例，固定落在本章起点，避免进度突然跳到章尾。
        val ratio = PositionMapper.ratio(charOffset, chapterChars)
        return PositionMapper.percent(item.bytesBefore, item.size.toLong(), ratio, totalWeight)
    }

    @Volatile
    private var characterCount = -1L

    override fun charCount(): Long {
        val cached = characterCount
        if (cached >= 0) return cached
        val count = charCountResumable(0, 0L) { _, _ -> }
        characterCount = count
        return count
    }

    /**
     * 从 [startChapter] 续算全书字数，每算完一章回调一次进度。
     *
     * 被中断时抛 [CancellationException]，但已经回调的进度仍然有效；调用方把
     * (下一章, 累计字数) 落盘后，下次可以接着算，不必从头解压整本书。
     */
    internal fun charCountResumable(startChapter: Int, startCount: Long, onProgress: (Int, Long) -> Unit): Long = withRead {
        var count = startCount
        val from = startChapter.coerceIn(0, spine.size)
        for (index in from until spine.size) {
            checkChapterInterrupted()
            val input = if (archive.has(spine[index].href)) {
                archive.openStream(spine[index].href, MAX_CHAPTER_STREAM_BYTES)
            } else {
                null
            }
            if (input != null) {
                input.use { count += EpubTextCounter.count(it) { checkChapterInterrupted() } }
            }
            onProgress(index + 1, count)
        }
        count
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        chapterCache.close()
        val write = readLock.writeLock()
        write.lock()
        try {
            try {
                archive.close()
            } catch (error: Exception) {
                // 释放失败必须可诊断；关闭仍视为完成，避免重复 close 卡住清理链。
                AppLog.w("EpubBook", "archive close failed ${AppLog.errorClass(error)}")
            } finally {
                content.clearCache()
                images.clear()
                fontLoader?.close()
                fontLoader = null
            }
        } finally {
            write.unlock()
        }
    }

    override fun onReadingChapter(index: Int) {
        if (closed.get() || spine.isEmpty()) return
        val clamped = index.coerceIn(0, spine.lastIndex)
        chapterCache.markCurrent(clamped)
        val keys = ArrayList<Int>(PRELOAD_RADIUS * 2)
        for (distance in 1..PRELOAD_RADIUS) {
            if (clamped - distance >= 0) keys.add(clamped - distance)
            if (clamped + distance <= spine.lastIndex) keys.add(clamped + distance)
        }
        if (keys.isEmpty()) return
        try {
            chapterCache.prefetch(keys, { virtual -> !closed.get() && virtual in spine.indices }) { virtual ->
                loadChapter(virtual)
            }
        } catch (_: Exception) {
            // Background preload must never affect the foreground chapter.
        } catch (_: OutOfMemoryError) {
            // A low-memory device simply gives up on the preload.
        }
    }

    private fun <T> withRead(block: () -> T): T {
        val read = readLock.readLock()
        read.lock()
        try {
            check(!closed.get()) { "EPUB archive already closed" }
            return block()
        } finally {
            read.unlock()
        }
    }

    /** Test/diagnostic view of the shared cache. */
    internal fun cachedKeys(): Set<Int> = chapterCache.cachedKeys()

    private companion object {
        // Admission limits bound source-byte equivalents and rule counts; larger sheets parse in full.
        const val MAX_IMAGE_PIXELS = 512 * 1024
        const val CHAPTER_IMAGE_PIXELS = 2 * 1024 * 1024
        const val MIN_IMAGE_PIXELS = 4096
        const val CHAPTER_CACHE_SIZE = 3
        const val CHAPTER_CACHE_BYTES = 2L * 1024L * 1024L
        const val MAX_CACHED_CHAPTER_BYTES = 720L * 1024L
        /** Hard bound on one XHTML stream; malformed ZIPs can expand far beyond their declared size. */
        const val MAX_CHAPTER_STREAM_BYTES = 32L * 1024L * 1024L
        const val PRELOAD_RADIUS = 1

        fun checkChapterInterrupted() {
            if (Thread.currentThread().isInterrupted) throw CancellationException("EPUB read cancelled")
        }

        fun stripExtension(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }
    }
}
