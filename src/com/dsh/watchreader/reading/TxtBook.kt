package com.dsh.watchreader.reading

import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.Limits
import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CancellationException
import com.dsh.watchreader.engine.PositionMapper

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
    /**
     * 每章可见正文字符数（UTF-16 code unit，已去掉行首行尾空白和空行）。
     *
     * 章内进度 offset 用的是 Block 文本坐标，而章节起点是原文字符位置，两者
     * 单位不同。打开时顺手算好这个数组，percent() 才能把章内进度映射回原文，
     * 不必等某章真正排版后再补算，也不会因首章未加载而把进度算成 0。
     */
    private val chapterVisibleChars: IntArray
    private val total: Int

    private var cachedIndex = -1
    private var cached: Chapter? = null

    init {
        // 只解码一次：旧实现先整流校验 UTF-8、再整流解码，32 MiB 的 TXT
        // 等于把全文跑了两遍且额外生成一份 CharBuffer。
        val decoded = load(file)
        text = checkNotNull(decoded.text)
        charsetName = checkNotNull(decoded.charset)

        author = AUTHOR.find(text.take(3000))?.groupValues?.get(1)?.trim { it <= ' ' }.orEmpty()
        val index = buildChapters(text)
        chapterTitles = index.titles
        chapterStart = index.starts
        chapterEnd = IntArray(chapterStart.size) { chapterStart.getOrElse(it + 1) { text.length } }
        chapterVisibleChars = countVisibleChars(text, chapterStart, chapterEnd)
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

    internal open class Decoded {
        @JvmField var text: String? = null
        @JvmField var charset: String? = null

        /** 少量坏字节保留 UTF-8 时替换出的 U+FFFD 数量；正常文件为 0。 */
        @JvmField var replacedChars: Int = 0
    }

    internal class ChapterIndex(val titles: Array<String>, val starts: IntArray)

    companion object {
        /** 章节数上限：明显是目录/损坏文件时退回固定分段，避免为每行建一章。 */
        private const val MAX_CHAPTERS = 20_000
        private const val FALLBACK_SEGMENT = 4000
        private const val UTF16_SAMPLE_BYTES = 8 * 1024
        private const val MIN_UTF16_ZERO_PERCENT = 1
        private const val MIN_UTF16_SCORE = 80

        private val AUTHOR = Regex("(?:作者|著者)[:：\\s]*([^\\n\\r]{1,30})")

        /**
         * 打开文件时只保留解码后的 String：先用 64 KiB 缓冲做一次全文 UTF-8
         * 合法性扫描/编码采样，再按选定编码流式解码到 StringBuilder。
         *
         * 旧实现 `file.readBytes()` + `String(bytes, charset)` 在 32 MiB 文件上
         * 会同时持有原始 byte[]、解码中间缓冲和最终 String；Host JVM 实测一次
         * 打开分配约 153 MB。流式路径不再把整份文件读进 byte[]，分配降到
         * 约 55–80 MB（仍保留整本 String，随机章节访问和翻页速度不变）。
         */
        private fun load(file: File): Decoded {
            val declared = file.length()
            if (declared > Limits.TXT_BYTES) {
                throw IOException("TXT 文件超过 ${Limits.sizeLabel(Limits.TXT_BYTES)}")
            }
            if (declared <= 0L) {
                return Decoded().apply {
                    text = ""
                    charset = "UTF-8"
                }
            }
            val sample = readSample(file)
            if (sample.isEmpty()) {
                return Decoded().apply {
                    text = ""
                    charset = "UTF-8"
                }
            }
            // BOM 优先；无 BOM UTF-16 用 NUL 结构判断，再做全文 UTF-8 扫描。
            if (sample.size >= 3 && byteAt(sample, 0) == 0xef && byteAt(sample, 1) == 0xbb && byteAt(sample, 2) == 0xbf) {
                return streamDecode(file, Charsets.UTF_8, "UTF-8", 3, declared, capacity = estimateUtf8Chars(sample, declared))
            }
            if (sample.size >= 2 && byteAt(sample, 0) == 0xff && byteAt(sample, 1) == 0xfe) {
                return streamDecode(file, Charsets.UTF_16LE, "UTF-16LE", 2, declared, capacity = (declared / 2).toInt())
            }
            if (sample.size >= 2 && byteAt(sample, 0) == 0xfe && byteAt(sample, 1) == 0xff) {
                return streamDecode(file, Charsets.UTF_16BE, "UTF-16BE", 2, declared, capacity = (declared / 2).toInt())
            }
            detectUtf16NoBom(sample)?.let { (charset, label) ->
                return streamDecode(file, charset, label, 0, declared, capacity = (declared / 2).toInt())
            }

            val scan = scanFile(file, declared)
            return if (scan.invalid == 0) {
                streamDecode(file, Charsets.UTF_8, "UTF-8", 0, declared, capacity = estimateUtf8Chars(sample, declared))
            } else if (scan.validNonAscii >= 1 && scan.invalid <= maxOf(2, scan.validNonAscii / 100)) {
                // 少量坏字节保留 UTF-8，替换字符只标出坏点，不把整本中文改判 GB18030。
                streamDecode(
                    file, Charsets.UTF_8, "UTF-8", 0, declared,
                    countReplaced = true, capacity = estimateUtf8Chars(sample, declared),
                )
            } else {
                streamDecode(
                    file, Charset.forName("GB18030"), "GB18030", 0, declared,
                    capacity = estimateGbChars(sample, declared),
                )
            }
        }

        /** 按样本估计解码后的字符数，预分配 StringBuilder，避免多次扩容复制。 */
        private fun estimateUtf8Chars(sample: ByteArray, declared: Long): Int {
            var ascii = 0
            var multi = 0
            for (value in sample) {
                if ((value.toInt() and 0xff) < 0x80) ascii++ else multi++
            }
            if (ascii + multi == 0) return 0
            val estimated = ((ascii + multi / 2.6) * declared).toLong() / sample.size
            return estimated.coerceAtMost(declared).toInt()
        }

        private fun estimateGbChars(sample: ByteArray, declared: Long): Int {
            var ascii = 0
            var multi = 0
            for (value in sample) {
                if ((value.toInt() and 0xff) < 0x80) ascii++ else multi++
            }
            if (ascii + multi == 0) return 0
            val estimated = (ascii + multi / 2) * declared / sample.size
            return estimated.coerceAtMost(declared).toInt()
        }

        private fun readSample(file: File): ByteArray =
            FileInputStream(file).use { input ->
                val buffer = ByteArray(minOf(8 * 1024, maxOf(16, file.length().toInt())))
                var offset = 0
                while (offset < buffer.size) {
                    val read = input.read(buffer, offset, buffer.size - offset)
                    if (read < 0) break
                    offset += read
                }
                if (offset == buffer.size) buffer else buffer.copyOf(offset)
            }

        private fun byteAt(data: ByteArray, index: Int) = data[index].toInt() and 0xff

        private fun scanFile(file: File, declared: Long): Utf8Scan {
            val scan = Utf8Scan()
            val validator = Utf8StreamScanner(scan)
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > Limits.TXT_BYTES) {
                        throw IOException("TXT 文件在打开期间变大，超过 ${Limits.sizeLabel(Limits.TXT_BYTES)}")
                    }
                    validator.feed(buffer, read)
                }
            }
            validator.finish()
            if (total != declared) throw IOException("TXT 文件在打开期间发生变化")
            return scan
        }

        private fun streamDecode(
            file: File,
            charset: Charset,
            label: String,
            skip: Int,
            declared: Long,
            countReplaced: Boolean = false,
            capacity: Int = 0,
        ): Decoded {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            val builder = StringBuilder(maxOf(1024, capacity))
            var replaced = 0
            val counting = CountingInputStream(FileInputStream(file))
            try {
                if (!skipFully(counting, skip.toLong())) {
                    throw IOException("TXT 文件在打开期间发生变化")
                }
                InputStreamReader(counting, decoder).use { reader ->
                    val chars = CharArray(16 * 1024)
                    while (true) {
                        val read = reader.read(chars)
                        if (read <= 0) break
                        if (countReplaced) {
                            for (index in 0 until read) if (chars[index] == '\uFFFD') replaced++
                        }
                        builder.append(chars, 0, read)
                    }
                }
                if (counting.count != declared) {
                    throw IOException("TXT 文件在打开期间发生变化")
                }
            } finally {
                try {
                    counting.close()
                } catch (_: Exception) {
                }
            }
            return Decoded().apply {
                text = builder.toString()
                this.charset = label
                replacedChars = replaced
            }
        }

        private fun skipFully(input: InputStream, count: Long): Boolean {
            var remaining = count
            while (remaining > 0L) {
                val skipped = input.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                    continue
                }
                if (input.read() < 0) return false
                remaining--
            }
            return true
        }

        private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
            var count = 0L

            override fun read(): Int {
                val value = super.read()
                if (value >= 0) count++
                return value
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val read = super.read(buffer, offset, length)
                if (read > 0) count += read
                return read
            }

            override fun skip(amount: Long): Long {
                val skipped = super.skip(amount)
                if (skipped > 0) count += skipped
                return skipped
            }
        }

        private class Utf8StreamScanner(private val scan: Utf8Scan) {
            private var remaining = 0
            private var first = 0
            private var secondSeen = false

            fun feed(data: ByteArray, length: Int) {
                var index = 0
                while (index < length) {
                    val value = data[index].toInt() and 0xff
                    if (remaining == 0) {
                        when {
                            value < 0x80 -> Unit
                            value in 0xC2..0xDF -> {
                                first = value
                                remaining = 1
                                secondSeen = false
                            }
                            value in 0xE0..0xEF -> {
                                first = value
                                remaining = 2
                                secondSeen = false
                            }
                            value in 0xF0..0xF4 -> {
                                first = value
                                remaining = 3
                                secondSeen = false
                            }
                            else -> scan.invalid++
                        }
                        index++
                        continue
                    }
                    if ((value and 0xC0) != 0x80) {
                        scan.invalid++
                        remaining = 0
                        continue
                    }
                    if (!secondSeen) {
                        val validSecond = when (first) {
                            0xE0 -> value >= 0xA0
                            0xED -> value <= 0x9F
                            0xF0 -> value >= 0x90
                            0xF4 -> value <= 0x8F
                            else -> true
                        }
                        if (!validSecond) {
                            scan.invalid++
                            remaining = 0
                            index++
                            continue
                        }
                        secondSeen = true
                    }
                    remaining--
                    if (remaining == 0) scan.validNonAscii++
                    index++
                }
            }

            fun finish() {
                if (remaining > 0) {
                    scan.invalid++
                    remaining = 0
                }
            }
        }

        @JvmStatic
        @JvmName("decode")
        internal fun decode(data: ByteArray): Decoded {
            fun byteAt(index: Int) = data[index].toInt() and 0xff

            if (data.isEmpty()) {
                return Decoded().apply {
                    text = ""
                    charset = "UTF-8"
                }
            }

            // BOM 有最高优先级；带 BOM 的文件即使尾部损坏也按声明编码解码，
            // 用替换字符保留前面已经正确的内容，而不是整本改判成 GB18030。
            if (data.size >= 3 && byteAt(0) == 0xef && byteAt(1) == 0xbb && byteAt(2) == 0xbf) {
                return decoded(data, 3, Charsets.UTF_8, "UTF-8")
            }
            if (data.size >= 2 && byteAt(0) == 0xff && byteAt(1) == 0xfe) {
                return decoded(data, 2, Charsets.UTF_16LE, "UTF-16LE")
            }
            if (data.size >= 2 && byteAt(0) == 0xfe && byteAt(1) == 0xff) {
                return decoded(data, 2, Charsets.UTF_16BE, "UTF-16BE")
            }

            // 无 BOM 的 UTF-16：NUL 字节成对出现在固定半字节位置。GB18030 正常
            // 正文几乎没有 NUL，而 UTF-16 的换行和大量拉丁字符都会产生 NUL。
            detectUtf16NoBom(data)?.let { (charset, label) ->
                return decoded(data, 0, charset, label)
            }

            val scan = scanUtf8(data)
            if (scan.invalid == 0) return decoded(data, 0, Charsets.UTF_8, "UTF-8")
            // 绝大多数内容仍是合法 UTF-8、只有极少数坏字节时，保留 UTF-8 并
            // 用替换字符标出坏点；整本改判 GB18030 会把几十万字中文全部弄乱。
            if (scan.validNonAscii >= 1 && scan.invalid <= maxOf(2, scan.validNonAscii / 100)) {
                return decoded(data, 0, Charsets.UTF_8, "UTF-8").also { it.replacedChars = countReplacements(checkNotNull(it.text)) }
            }
            return decoded(data, 0, Charset.forName("GB18030"), "GB18030")
        }

        private fun decoded(data: ByteArray, skip: Int, charset: Charset, label: String): Decoded =
            Decoded().apply {
                text = String(data, skip, data.size - skip, charset)
                this.charset = label
            }

        /**
         * 无 BOM UTF-16 探测：在高半字节位置统计 NUL，并检查解码后的控制字符比例。
         * 同时尝试 LE/BE，取证据更多的一侧；GB18030 文本的 NUL 比例通常接近 0。
         */
        private fun detectUtf16NoBom(data: ByteArray): Pair<Charset, String>? {
            if (data.size < 32) return null
            val le = utf16Score(data, littleEndian = true)
            val be = utf16Score(data, littleEndian = false)
            val best = maxOf(le, be)
            if (best < MIN_UTF16_SCORE) return null
            // 两种端序得分相同说明样本里没有足够的结构信息，宁可回退 GB18030。
            if (le == be) return null
            return if (le > be) Charsets.UTF_16LE to "UTF-16LE?" else Charsets.UTF_16BE to "UTF-16BE?"
        }

        private fun utf16Score(data: ByteArray, littleEndian: Boolean): Int {
            val sample = minOf(data.size, UTF16_SAMPLE_BYTES) and 1.inv()
            val units = sample / 2
            if (units < 8) return 0
            var zeroHigh = 0
            for (unit in 0 until units) {
                val high = data[unit * 2 + if (littleEndian) 1 else 0].toInt() and 0xff
                if (high == 0) zeroHigh++
            }
            val zeroScore = zeroHigh * 100 / units
            if (zeroScore < MIN_UTF16_ZERO_PERCENT) return 0
            val charset = if (littleEndian) Charsets.UTF_16LE else Charsets.UTF_16BE
            val text = String(data, 0, sample, charset)
            var controls = 0
            var printable = 0
            for (ch in text) {
                if (ch == '\n' || ch == '\r' || ch == '\t') {
                    printable++
                } else if (ch.isISOControl() || ch == '\uFFFD') {
                    controls++
                } else {
                    printable++
                }
            }
            if (controls * 100 > text.length * 2) return 0
            val printableScore = if (text.isEmpty()) 0 else printable * 100 / text.length
            if (printableScore < 80) return 0
            return zeroScore + printableScore
        }

        private class Utf8Scan {
            var invalid = 0
            var validNonAscii = 0
        }

        /**
         * 全文 UTF-8 合法性扫描（不分配解码缓冲）。
         *
         * 旧实现只采头/中/尾三段，未采样区域的坏字节会被静默替换成 U+FFFD。
         * 这里顺序验证每个序列：合法多字节序列计入 validNonAscii，坏序列只前进
         * 一个字节并计数，供调用方判断“少量损坏”还是“根本不是 UTF-8”。
         */
        private fun scanUtf8(data: ByteArray): Utf8Scan {
            val scan = Utf8Scan()
            var index = 0
            val size = data.size
            while (index < size) {
                val first = data[index].toInt() and 0xff
                if (first < 0x80) {
                    index++
                    continue
                }
                val length = when {
                    first in 0xC2..0xDF -> 2
                    first in 0xE0..0xEF -> 3
                    first in 0xF0..0xF4 -> 4
                    else -> 0
                }
                if (length == 0 || !validSequence(data, index, length)) {
                    scan.invalid++
                    index++
                    continue
                }
                scan.validNonAscii++
                index += length
            }
            return scan
        }

        private fun validSequence(data: ByteArray, index: Int, length: Int): Boolean {
            if (index + length > data.size) return false
            val second = data[index + 1].toInt() and 0xff
            if ((second and 0xC0) != 0x80) return false
            when (length) {
                2 -> return true
                3 -> {
                    val first = data[index].toInt() and 0xff
                    if (first == 0xE0 && second < 0xA0) return false
                    if (first == 0xED && second > 0x9F) return false
                }
                4 -> {
                    val first = data[index].toInt() and 0xff
                    if (first == 0xF0 && second < 0x90) return false
                    if (first == 0xF4 && second > 0x8F) return false
                }
            }
            for (offset in 2 until length) {
                if ((data[index + offset].toInt() and 0xC0) != 0x80) return false
            }
            return true
        }

        private fun countReplacements(text: String): Int {
            var count = 0
            for (ch in text) if (ch == '\uFFFD') count++
            return count
        }

        /**
         * 一次线性扫描建立章节索引。
         *
         * 章节规则在 [TxtChapterRules]，这里只负责按行推进、限制章节数并生成
         * 固定分段回退。只有首字可能开头的行才进入规则匹配，正文行基本不消耗
         * 正则/字符串分配。
         */
        internal fun buildChapters(text: String): ChapterIndex {
            val starts = ArrayList<Int>()
            val names = ArrayList<String>()
            var lineStart = 0
            val length = text.length
            while (lineStart <= length) {
                val newline = text.indexOf('\n', lineStart)
                val lineEnd = if (newline < 0) length else newline
                val title = TxtChapterRules.match(text, lineStart, lineEnd)
                if (title != null) {
                    starts.add(lineStart)
                    names.add(title)
                    if (starts.size >= MAX_CHAPTERS) break
                }
                if (newline < 0) break
                lineStart = newline + 1
            }
            // 只识别到 1 个标记且位置很靠后：多半是正文里的假标题，继续固定分段。
            val onlyLateMarker = starts.size == 1 && starts[0] > 0 && starts[0].toLong() * 20L > length
            if (starts.isEmpty() || starts.size >= MAX_CHAPTERS || onlyLateMarker) {
                return fixedSegments(text)
            }
            if (starts.first() != 0) {
                starts.add(0, 0)
                names.add(0, "开始")
            }
            return ChapterIndex(names.toTypedArray(), starts.toIntArray())
        }

        private fun fixedSegments(text: String): ChapterIndex {
            val starts = ArrayList<Int>()
            val names = ArrayList<String>()
            var boundary = 0
            while (boundary < text.length) {
                var start = boundary
                if (boundary > 0) {
                    val newline = text.indexOf('\n', maxOf(0, boundary - 400))
                    if (newline in boundary - 400 until boundary + 400) start = newline + 1
                }
                starts.lastOrNull()?.let { start = maxOf(start, it + 1) }
                if (start < text.length) {
                    starts.add(start)
                    names.add("第 ${starts.size} 段")
                }
                boundary += FALLBACK_SEGMENT
            }
            if (starts.isEmpty()) {
                starts.add(0)
                names.add("正文")
            }
            return ChapterIndex(names.toTypedArray(), starts.toIntArray())
        }

        /**
         * 与 chapter() 完全相同的可见文本口径：按行去掉首尾空白，空行不计。
         * 一次顺序扫描整本书，不创建子串；章节数与内存都与书大小线性相关。
         */
        internal fun countVisibleChars(text: String, starts: IntArray, ends: IntArray): IntArray {
            val counts = IntArray(starts.size)
            for (index in starts.indices) {
                val end = ends[index]
                var position = starts[index]
                var count = 0
                while (position < end) {
                    var lineEnd = text.indexOf('\n', position)
                    if (lineEnd < 0 || lineEnd > end) lineEnd = end
                    var from = position
                    while (from < lineEnd && text[from] <= ' ') from++
                    var to = lineEnd
                    while (to > from && text[to - 1] <= ' ') to--
                    count += to - from
                    position = lineEnd + 1
                }
                counts[index] = count
            }
            return counts
        }

    }
}
