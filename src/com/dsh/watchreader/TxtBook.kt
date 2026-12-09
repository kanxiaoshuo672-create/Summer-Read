package com.dsh.watchreader

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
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
        val decoded = decode(readAll(file))
        text = checkNotNull(decoded.text)
        charsetName = checkNotNull(decoded.charset)

        author = AUTHOR.find(text.take(3000))?.groupValues?.get(1)?.trim { it <= ' ' }.orEmpty()
        val starts = ArrayList<Int>()
        val names = ArrayList<String>()
        for (match in CHAPTER.findAll(text)) {
            val line = match.value.trim { it <= ' ' }
            if (line.length > 40) continue
            starts.add(match.range.first)
            names.add(line)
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
        chapterTitles = names.toTypedArray()
        chapterStart = starts.toIntArray()
        chapterEnd = IntArray(starts.size) { starts.getOrElse(it + 1) { text.length } }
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
        val section = text.substring(chapterStart[chapterIndex], chapterEnd[chapterIndex])
        for (line in section.splitToSequence('\n')) {
            if (Thread.currentThread().isInterrupted) throw CancellationException("TXT chapter read cancelled")
            val trimmed = line.trim { it <= ' ' }
            if (trimmed.isEmpty()) continue
            chapter.blocks.add(Block.text(trimmed))
            chapter.chars += trimmed.length
        }
        chapter.weight = section.length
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

    companion object {
        private val CHAPTER = Regex(
            "(?m)^[ \\t\\u3000]*(第[0-9零〇一二三四五六七八九十百千万两]{1,10}[章节回卷集部篇]" +
                "|序章|楔子|引子|前言|后记|尾声|番外)[^\\n]{0,30}$"
        )
        private val AUTHOR = Regex("(?:作者|著者)[:：\\s]*([^\\n\\r]{1,30})")

        private fun readAll(file: File): ByteArray {
            val length = file.length()
            if (length > Limits.TXT_BYTES) {
                throw IOException("TXT 文件超过 ${Limits.sizeLabel(Limits.TXT_BYTES)}")
            }
            val input = FileInputStream(file)
            try {
                val output = ByteArrayOutputStream(minOf(length, 1L shl 20).toInt())
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count <= 0) break
                    output.write(buffer, 0, count)
                }
                return output.toByteArray()
            } finally {
                input.close()
            }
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
                validUtf8(data) -> {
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

        private fun validUtf8(data: ByteArray): Boolean {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(data))
                true
            } catch (_: CharacterCodingException) {
                false
            }
        }
    }
}
