package com.dsh.watchreader.reading

import android.graphics.Bitmap
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.engine.PositionMapper
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * TXT 书籍门面：持有整本文本与章节索引，负责进度/字数/章节缓存。
 *
 * 编码探测与流式解码在 [TxtEncoding]，章节标题/边界在 [TxtChapterIndexer]，
 * 行到 Block 的转换在 [TxtBlockReader]；三者都不持有 Book 生命周期。
 */
open class TxtBook @Throws(IOException::class) constructor(private val file: File) : Book {
    private val title = file.name.let { name ->
        val extension = name.lastIndexOf('.')
        if (extension > 0) name.substring(0, extension) else name
    }
    private val text: String
    private val charsetName: String
    private val author: String
    private val chapterTitles: Array<String>
    private val chapterStart: IntArray
    private val chapterEnd: IntArray
    private val chapterVolumeHeaders: BooleanArray
    private val chapterVolumeIndexes: IntArray
    private val chapterVolumeCount: Int

    /**
     * 每章可见正文字符数（UTF-16 code unit，已去掉行首行尾空白和空行）。
     *
     * 章内进度 offset 用的是 Block 文本坐标，而章节起点是原文字符位置，两者
     * 单位不同。打开时顺手算好这个数组，percent() 才能把章内进度映射回原文。
     */
    private val chapterVisibleChars: IntArray
    private val total: Int

    private var cachedIndex = -1
    private var cached: Chapter? = null

    init {
        // 只解码一次：旧实现先整流校验 UTF-8、再整流解码，32 MiB 的 TXT
        // 等于把全文跑了两遍且额外生成一份 CharBuffer。
        val decoded = TxtEncoding.load(file)
        text = checkNotNull(decoded.text)
        charsetName = checkNotNull(decoded.charset)

        author = AUTHOR.find(text.take(3000))?.groupValues?.get(1)?.trim { it <= ' ' }.orEmpty()
        val index = TxtChapterIndexer.buildChapters(text)
        chapterTitles = index.titles
        chapterStart = index.starts
        chapterEnd = IntArray(chapterStart.size) { chapterStart.getOrElse(it + 1) { text.length } }
        chapterVolumeHeaders = index.volumeHeaders
        chapterVolumeIndexes = index.volumeIndexes
        chapterVolumeCount = index.volumeCount
        chapterVisibleChars = TxtChapterIndexer.countVisibleChars(text, chapterStart, chapterEnd)
        total = text.length
    }

    override fun title(): String = title

    override fun author(): String = author

    override fun format(): String = "TXT"

    override fun file(): File = file

    override fun chapterCount(): Int = chapterStart.size

    /** 诊断用：实际采用的编码标签（不参与阅读坐标）。 */
    internal fun charsetName(): String = charsetName

    override fun chapterTitle(index: Int): String = chapterTitles[index.coerceIn(chapterTitles.indices)]

    override fun isVolumeHeader(index: Int): Boolean = chapterVolumeHeaders.getOrNull(index) ?: false

    override fun chapterVolumeIndex(index: Int): Int = chapterVolumeIndexes.getOrNull(index) ?: -1

    override fun volumeCount(): Int = chapterVolumeCount

    override fun chapter(index: Int): Chapter {
        val chapterIndex = index.coerceIn(0, chapterCount() - 1)
        if (chapterIndex == cachedIndex) cached?.let { return it }

        val start = chapterStart[chapterIndex]
        val end = chapterEnd[chapterIndex]
        val chapter = TxtBlockReader.read(text, start, end).apply {
            title = chapterTitles[chapterIndex]
            weight = end - start
        }
        cachedIndex = chapterIndex
        cached = chapter
        return chapter
    }

    override fun image(path: String?, targetWidth: Int): Bitmap? = null

    override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int {
        if (total <= 0 || chapterStart.isEmpty()) return 0
        val index = chapterIndex.coerceIn(0, chapterStart.size - 1)
        // 章内偏移是可见文本坐标；章节起止是原文坐标，必须按本章可见字数
        // 折算，不能直接相加。空章节（只有空白行）固定落在本章起点。
        val chars = chapterVisibleChars[index].takeIf { it > 0 } ?: chapterChars.coerceAtLeast(0)
        val ratio = PositionMapper.ratio(charOffset, chars)
        val weight = (chapterEnd[index] - chapterStart[index]).toLong()
        return PositionMapper.percent(chapterStart[index].toLong(), weight, ratio, total.toLong())
    }

    /** 测试/诊断：章内可见字符数（UTF-16 code unit）。 */
    internal fun visibleChars(index: Int): Int = chapterVisibleChars[index.coerceIn(chapterVisibleChars.indices)]

    /** 测试/诊断：章节在原文中的半开区间。 */
    internal fun rawRange(index: Int): IntRange {
        val clamped = index.coerceIn(chapterStart.indices)
        return chapterStart[clamped] until chapterEnd[clamped]
    }

    @Volatile
    private var characterCount = -1L

    override fun charCount(): Long {
        var count = characterCount
        if (count >= 0) return count
        count = 0
        for (ch in text) {
            if (Thread.currentThread().isInterrupted) throw CancellationException("TXT word count cancelled")
            if (!ch.isWhitespace()) count++
        }
        characterCount = count
        return count
    }

    override fun close() = Unit

    companion object {
        private val AUTHOR = Regex("(?:作者|著者)[:：\\s]*([^\\n\\r]{1,30})")

        /** 字节级编码测试入口；生产打开路径使用 [TxtEncoding.load] 流式解码。 */
        @JvmStatic
        @JvmName("decode")
        internal fun decode(data: ByteArray): Decoded = TxtEncoding.decode(data)
    }
}
