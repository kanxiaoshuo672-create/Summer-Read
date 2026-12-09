package com.dsh.watchreader

import android.graphics.Bitmap
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CancellationException

/** TXT：整文本 + 章节索引 + 按段落切块。 */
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
    private val total: Int

    private var cachedIndex = -1
    private var cached: Chapter? = null

    init {
        // 只解码一次：旧实现先整流校验 UTF-8、再整流解码，32 MiB 的 TXT
        // 等于把全文跑了两遍且额外生成一份 CharBuffer。
        val decoded = decode(readAll(file))
        text = checkNotNull(decoded.text)
        charsetName = checkNotNull(decoded.charset)

        author = AUTHOR.find(text.take(3000))?.groupValues?.get(1)?.trim { it <= ' ' }.orEmpty()
        val index = buildChapters(text)
        chapterTitles = index.titles
        chapterStart = index.starts
        chapterEnd = IntArray(chapterStart.size) { chapterStart.getOrElse(it + 1) { text.length } }
        total = text.length
    }

    override fun title(): String = title

    override fun author(): String = author

    override fun format(): String = "TXT"

    override fun file(): File = file

    override fun chapterCount(): Int = chapterStart.size

    override fun chapterTitle(index: Int): String = chapterTitles[index.coerceIn(chapterTitles.indices)]

    override fun chapter(index: Int): Chapter {
        val chapterIndex = index.coerceIn(0, chapterCount() - 1)
        if (chapterIndex == cachedIndex) cached?.let { return it }

        val chapter = Chapter()
        chapter.title = chapterTitles[chapterIndex]
        val start = chapterStart[chapterIndex]
        val end = chapterEnd[chapterIndex]
        // 直接在全书字符串上按行扫描，不再先 substring 出一整章副本。
        var position = start
        while (position < end) {
            if (Thread.currentThread().isInterrupted) throw CancellationException("TXT chapter read cancelled")
            var lineEnd = text.indexOf('\n', position)
            if (lineEnd < 0 || lineEnd > end) lineEnd = end
            var from = position
            while (from < lineEnd && text[from] <= ' ') from++
            var to = lineEnd
            while (to > from && text[to - 1] <= ' ') to--
            if (to > from) {
                val line = text.substring(from, to)
                chapter.blocks.add(Block.text(line))
                chapter.chars += line.length
            }
            position = lineEnd + 1
        }
        chapter.weight = end - start
        cachedIndex = chapterIndex
        cached = chapter
        return chapter
    }

    override fun image(path: String?, targetWidth: Int): Bitmap? = null

    override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int {
        if (total <= 0) return 0
        val offset = chapterStart[chapterIndex.coerceIn(0, chapterCount() - 1)] + charOffset.coerceAtLeast(0)
        return minOf(100L, offset * 100L / total).toInt()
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

    internal open class Decoded {
        @JvmField var text: String? = null
        @JvmField var charset: String? = null
    }

    internal class ChapterIndex(val titles: Array<String>, val starts: IntArray)

    companion object {
        /** 编码探测只看开头这么多字节，足够区分 UTF-8 / UTF-16 / GBK。 */
        private const val SAMPLE_BYTES = 64 * 1024

        private val CHAPTER = Regex(
            "(?m)^[ \\t\\u3000]*(第[0-9零〇一二三四五六七八九十百千万两]{1,10}[章节回卷集部篇]" +
                "|序章|楔子|引子|前言|后记|尾声|番外)[^\\n]{0,30}$"
        )
        private val AUTHOR = Regex("(?:作者|著者)[:：\\s]*([^\\n\\r]{1,30})")

        /** 可能是章节标题行的首字，用来把正则限制在极少数候选行上。 */
        private const val CHAPTER_INITIALS = "第序楔引前后尾番"

        private fun readAll(file: File): ByteArray {
            val length = file.length()
            if (length > Limits.TXT_BYTES) {
                throw IOException("TXT 文件超过 ${Limits.sizeLabel(Limits.TXT_BYTES)}")
            }
            // readBytes 按文件长度一次分配，旧实现用 ByteArrayOutputStream
            // 扩容复制，32 MiB 文件会多占一份且多拷一遍。
            return file.readBytes()
        }

        @JvmStatic
        @JvmName("decode")
        internal fun decode(data: ByteArray): Decoded {
            fun byteAt(index: Int) = data[index].toInt() and 0xff

            val charset: Charset
            val label: String
            val skip: Int
            when {
                data.size >= 3 && byteAt(0) == 0xef && byteAt(1) == 0xbb && byteAt(2) == 0xbf -> {
                    charset = Charsets.UTF_8
                    label = "UTF-8"
                    skip = 3
                }
                data.size >= 2 && byteAt(0) == 0xff && byteAt(1) == 0xfe -> {
                    charset = Charsets.UTF_16LE
                    label = "UTF-16LE"
                    skip = 2
                }
                data.size >= 2 && byteAt(0) == 0xfe && byteAt(1) == 0xff -> {
                    charset = Charsets.UTF_16BE
                    label = "UTF-16BE"
                    skip = 2
                }
                looksLikeUtf8(data) -> {
                    charset = Charsets.UTF_8
                    label = "UTF-8"
                    skip = 0
                }
                looksLikeUtf16Le(data) -> {
                    charset = Charsets.UTF_16LE
                    label = "UTF-16LE?"
                    skip = 0
                }
                else -> {
                    charset = Charset.forName("GB18030")
                    label = "GB18030"
                    skip = 0
                }
            }
            return Decoded().apply {
                text = String(data, skip, data.size - skip, charset)
                this.charset = label
            }
        }

        private fun looksLikeUtf16Le(data: ByteArray): Boolean {
            val sample = minOf(data.size, 4096)
            return sample > 64 && (1 until sample step 2).count { data[it] == 0.toByte() } > sample / 4
        }

        /**
         * 用三段样本判断是不是 UTF-8。
         *
         * 旧实现用严格解码器把整个文件跑一遍再丢掉结果，32 MiB 文本在手表上
         * 就要多花一份完整解码的时间与内存。只在开头取样会漏掉「前面全是
         * ASCII、后面才是 GBK 正文」的书，所以取头、中、尾三段（各 64 KiB），
         * 任一段非法就退回 GB18030；采样区间会截到完整字符边界，避免误判。
         */
        private fun looksLikeUtf8(data: ByteArray): Boolean {
            if (data.isEmpty()) return true
            for (range in sampleRanges(data.size)) {
                val start = alignStart(data, range.first)
                val end = if (range.second >= data.size) range.second else alignEnd(data, range.second)
                if (end <= start) continue
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                try {
                    decoder.decode(ByteBuffer.wrap(data, start, end - start))
                } catch (_: CharacterCodingException) {
                    return false
                }
            }
            return true
        }

        /** 头、中、尾三段采样区间；文件不大时直接用整份数据。 */
        private fun sampleRanges(size: Int): List<Pair<Int, Int>> {
            if (size <= SAMPLE_BYTES) return listOf(0 to size)
            val middle = (size - SAMPLE_BYTES) / 2
            val tail = size - SAMPLE_BYTES
            return listOf(0 to SAMPLE_BYTES, middle to middle + SAMPLE_BYTES, tail to size)
        }

        /** 跳过续字节，保证区间从字符起始位置开始。 */
        private fun alignStart(data: ByteArray, start: Int): Int {
            var position = start
            while (position < data.size && (data[position].toInt() and 0xC0) == 0x80) position++
            return position
        }

        /** 回退尾部可能被截断的字符，避免把半个序列当成非法 UTF-8。 */
        private fun alignEnd(data: ByteArray, end: Int): Int {
            var position = end
            while (position > 0 && (data[position - 1].toInt() and 0xC0) == 0x80) position--
            if (position > 0 && (data[position - 1].toInt() and 0x80) != 0) position--
            return position
        }

        /**
         * 一次线性扫描建立章节索引。
         *
         * 旧实现对全书跑多行正则 `findAll`，32 MiB 文本要匹配上千万个起点；
         * 现在按行推进，只有首字命中 [CHAPTER_INITIALS] 且长度不超过 40 的
         * 行才会真正跑一次正则，匹配结果与原实现一致。
         */
        internal fun buildChapters(text: String): ChapterIndex {
            val starts = ArrayList<Int>()
            val names = ArrayList<String>()
            var lineStart = 0
            val length = text.length
            while (lineStart <= length) {
                val newline = text.indexOf('\n', lineStart)
                val lineEnd = if (newline < 0) length else newline
                val title = matchChapterLine(text, lineStart, lineEnd)
                if (title != null) {
                    starts.add(lineStart)
                    names.add(title)
                }
                if (newline < 0) break
                lineStart = newline + 1
            }
            if (starts.size < 2) {
                starts.clear()
                names.clear()
                for (boundary in text.indices step 4000) {
                    var start = boundary
                    if (boundary > 0) {
                        val newline = text.indexOf('\n', boundary - 400)
                        if (newline > 0 && newline < boundary + 400) start = newline + 1
                    }
                    starts.lastOrNull()?.let { start = maxOf(start, it + 1) }
                    starts.add(start)
                    names.add("第 ${starts.size} 段")
                }
                if (starts.isEmpty()) {
                    starts.add(0)
                    names.add("正文")
                }
            }
            if (starts.first() != 0) {
                starts.add(0, 0)
                names.add(0, "开始")
            }
            return ChapterIndex(names.toTypedArray(), starts.toIntArray())
        }

        private fun matchChapterLine(text: String, lineStart: Int, lineEnd: Int): String? {
            var from = lineStart
            while (from < lineEnd && (text[from] == ' ' || text[from] == '\t' || text[from] == '\u3000')) from++
            var to = lineEnd
            while (to > from && text[to - 1] <= ' ') to--
            if (to - from < 2 || to - from > 40) return null
            if (CHAPTER_INITIALS.indexOf(text[from]) < 0) return null
            val line = text.substring(from, to)
            if (!CHAPTER.matches(line)) return null
            return line
        }
    }
}
