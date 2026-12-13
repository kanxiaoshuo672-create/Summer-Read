package com.dsh.watchreader.epub

import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import android.graphics.Bitmap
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
import com.dsh.watchreader.reading.SingleFlight

/** EPUB2/3 协调器：容器 → OPF/spine → 目录 → 章节/图片/字数；具体解析在 epub 包。 */
open class EpubBook @Throws(IOException::class) constructor(private val file: File) : Book {
    private class SpineItem(val href: String) {
        var title: String? = null
        var size = 0
        var bytesBefore = 0L
    }

    private val archive = EpubArchive(file)
    private val images = EpubImageLoader(archive)
    private val content = EpubContentParser(archive) { checkChapterInterrupted() }
    private val closed = AtomicBoolean(false)
    private val spine = mutableListOf<SpineItem>()
    private lateinit var packageInfo: EpubPackage
    private var title = stripExtension(file.name)
    private var author = ""
    private var totalWeight = 0L

    // 章节缓存：翻回上一章、改字号重新排版、打开阅读菜单后再回来都命中缓存，
    // 不必重新解压 + 解析 XHTML。LinkedHashMap 访问序即 LRU 顺序。
    private val chapterCache = object : LinkedHashMap<Int, Chapter>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Chapter>?): Boolean =
            size > CHAPTER_CACHE_SIZE
    }

    // Single-flight：同一章同时被搜索、排版、字数统计等多个线程请求时只解析一次，
    // 其他线程等待同一个结果。等待者不持有 ZIP 流，也不会重复解压 XHTML。
    private val inFlight = SingleFlight<Int, Chapter>()
    private val chapterParses = AtomicInteger()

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
        val titles = hashMapOf<String, String>()
        val ncxPath = packageInfo.tocId?.let { packageInfo.manifest[it]?.href }
            ?: packageInfo.manifest.values.firstOrNull { "dtbncx" in it.mediaType }?.href
        if (ncxPath != null) parseNcx(ncxPath, titles)
        // EPUB3 常同时带 NCX 与 nav；NCX 只有部分条目时也要用 nav 补齐，不能整份跳过。
        val navPath = packageInfo.manifest.values.firstOrNull { EpubCssParser.hasWord(it.properties, "nav") }?.href
        if (navPath != null && navPath != ncxPath) parseNav(navPath, titles)
        for (item in spine) {
            item.title = titles[item.href]?.takeIf { it.isNotEmpty() }
        }
    }

    private fun parseNcx(path: String, titles: MutableMap<String, String>) {
        val bytes = try {
            archive.read(path) ?: return
        } catch (error: Exception) {
            AppLog.d("EpubBook", "ncx unreadable ${AppLog.errorClass(error)}")
            return
        }
        try {
            for ((key, value) in EpubNavigation.parseNcx(ByteArrayInputStream(bytes), path)) {
                if (key !in titles) titles[key] = value
            }
        } catch (error: Exception) {
            AppLog.d("EpubBook", "ncx unavailable ${AppLog.errorClass(error)}")
        }
    }

    private fun parseNav(path: String, titles: MutableMap<String, String>) {
        val bytes = try {
            archive.read(path) ?: return
        } catch (error: Exception) {
            AppLog.d("EpubBook", "nav unreadable ${AppLog.errorClass(error)}")
            return
        }
        try {
            for ((key, value) in EpubNavigation.parseNav(ByteArrayInputStream(bytes), path)) {
                if (key !in titles) titles[key] = value
            }
        } catch (error: Exception) {
            AppLog.d("EpubBook", "nav unavailable ${AppLog.errorClass(error)}")
        }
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
        val item = spine.getOrNull(index.coerceIn(0, spine.lastIndex)) ?: return false
        return archive.has(item.href)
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
        synchronized(chapterCache) { chapterCache[clamped] }?.let { return it }

        return inFlight.run(clamped) {
            chapterParses.incrementAndGet()
            val chapter = parseChapter(clamped)
            // 先发布缓存再唤醒等待者：等待者返回后再次请求会直接命中。
            if (chapter.chars <= MAX_CACHED_CHAPTER_CHARS) {
                synchronized(chapterCache) { chapterCache[clamped] = chapter }
            }
            chapter
        }
    }

    private fun parseChapter(clamped: Int): Chapter {
        val chapter = Chapter()
        chapter.title = chapterTitle(clamped)
        val item = spine[clamped]
        chapter.weight = item.size
        if (archive.has(item.href)) {
            try {
                // 两遍流式解析：本章 XHTML 各打开一次，不把整棵树或整份文件读进堆。
                val path = item.href
                content.parse({ archive.openStream(path) }, EpubPathResolver.directory(path), chapter)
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
        return chapter
    }

    /** 仅测试/诊断使用：统计真正进入解析的章节次数。 */
    internal fun chapterParseCount(): Int = chapterParses.get()

    override fun image(path: String?, targetWidth: Int): Bitmap? {
        return image(path ?: return null, targetWidth, Int.MAX_VALUE)
    }

    internal fun image(path: String, targetWidth: Int, targetHeight: Int, maxPixels: Int = MAX_IMAGE_PIXELS): Bitmap? =
        try {
            images.decode(path, targetWidth, targetHeight, maxPixels)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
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
    internal fun charCountResumable(startChapter: Int, startCount: Long, onProgress: (Int, Long) -> Unit): Long {
        check(!closed.get()) { "EPUB archive already closed" }
        var count = startCount
        val from = startChapter.coerceIn(0, spine.size)
        for (index in from until spine.size) {
            checkChapterInterrupted()
            val input = if (archive.has(spine[index].href)) archive.openStream(spine[index].href) else null
            if (input != null) {
                input.use { count += EpubTextCounter.count(it) { checkChapterInterrupted() } }
            }
            onProgress(index + 1, count)
        }
        return count
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            archive.close()
        } catch (error: Exception) {
            // 释放失败必须可诊断；关闭仍视为完成，避免重复 close 卡住清理链。
            AppLog.w("EpubBook", "archive close failed ${AppLog.errorClass(error)}")
        } finally {
            content.clearCache()
            images.clear()
            synchronized(chapterCache) { chapterCache.clear() }
            inFlight.clear()
        }
    }

    private companion object {
        // Admission limits bound source-byte equivalents and rule counts; larger sheets parse in full.
        const val MAX_IMAGE_PIXELS = 512 * 1024
        const val CHAPTER_IMAGE_PIXELS = 2 * 1024 * 1024
        const val MIN_IMAGE_PIXELS = 4096
        const val CHAPTER_CACHE_SIZE = 3
        const val MAX_CACHED_CHAPTER_CHARS = 300_000

        fun checkChapterInterrupted() {
            if (Thread.currentThread().isInterrupted) throw CancellationException("EPUB read cancelled")
        }

        fun stripExtension(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }
    }
}
