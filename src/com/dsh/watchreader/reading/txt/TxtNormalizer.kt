package com.dsh.watchreader.reading.txt

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CancellationException

internal class TxtNormalizationResult(
    val chapters: List<TxtChapterMeta>?,
    val normalizedBytes: Long,
    val normalizedChars: Int,
    val totalSourceChars: Int,
    val totalCharCount: Long,
    val author: String,
    val checkpoints: List<TxtCharCheckpoint>,
)

/**
 * 边解码边把正文写成“无 BOM、UTF-8、只含 LF”的规范化文件，同时建立章节索引。
 *
 * 不创建整本 String；标题候选只保留一行前 40 个字符，图片/超长行不会把整行
 * 复制进内存。源字符坐标单独保留，供旧进度百分比继续使用。
 */
internal class TxtNormalizer(
    private val source: File,
    private val choice: TxtEncodingChoice,
    private val output: File,
    private val declaredBytes: Long,
) {
    private val line = TxtLineScanner()
    private val chapters = TxtChapterScanner()
    private val checkpoints = ArrayList<TxtCharCheckpoint>()
    private val authorPrefix = StringBuilder(3000)
    private val counter = TxtUtf8Counter()
    private val chunk = CharArray(16 * 1024)
    private var chunkLength = 0
    private var outputChars = 0
    private var outputBytes = 0L
    private var nextCheckpoint = CHECKPOINT_CHARS
    private var lineStartChar = 0
    private var lineStartByte = 0L
    private var lineStartSource = 0
    private var sourcePosition = 0
    private var pendingCr = false
    private var sourceChars = 0
    private var charCount = 0L

    fun normalize(): TxtNormalizationResult {
        checkpoints.add(TxtCharCheckpoint(0, 0L))
        val raw = FileOutputStream(output)
        val writer = OutputStreamWriter(raw, Charsets.UTF_8)
        try {
            decodeInto(writer)
            finishLine()
            outputBytes += counter.finish()
            flushChunk(writer)
            writer.flush()
            raw.fd.sync()
            writer.close()
        } catch (error: Throwable) {
            runCatching { writer.close() }
            throw error
        }
        if (output.length() != outputBytes) {
            throw IOException("TXT 规范化文件长度与解码结果不一致")
        }
        val metadata = chapterMeta()
        return TxtNormalizationResult(
            metadata,
            outputBytes,
            outputChars,
            sourceChars,
            charCount,
            authorName(),
            checkpoints,
        )
    }

    /** 保持旧实现的 ASCII 空格裁剪口径，不能用默认 Unicode 空白规则。 */
    @Suppress("TrimLambda")
    private fun authorName(): String =
        AUTHOR.find(authorPrefix)?.groupValues?.get(1)?.trim { it <= ' ' }.orEmpty()

    private fun decodeInto(writer: OutputStreamWriter) {
        val decoder = choice.charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val counting = CountingInputStream(FileInputStream(source))
        try {
            if (!skipFully(counting, choice.skipBytes)) throw IOException("TXT 文件在打开期间发生变化")
            val reader = InputStreamReader(BufferedInputStream(counting, 64 * 1024), decoder)
            reader.use { input ->
                val buffer = CharArray(16 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) {
                        throw CancellationException("TXT normalize cancelled")
                    }
                    val read = input.read(buffer)
                    if (read <= 0) break
                    for (index in 0 until read) consume(buffer[index], writer)
                }
            }
        } finally {
            runCatching { counting.close() }
        }
        if (pendingCr) {
            emitNewline(writer, sourcePosition)
            pendingCr = false
        }
        if (counting.count != declaredBytes) throw IOException("TXT 文件在打开期间发生变化")
    }

    private fun consume(ch: Char, writer: OutputStreamWriter) {
        sourceChars++
        if (authorPrefix.length < AUTHOR_PREFIX) authorPrefix.append(ch)
        if (!ch.isWhitespace()) charCount++
        if (pendingCr) {
            if (ch == '\n') {
                emitNewline(writer, sourcePosition + 1)
                pendingCr = false
                sourcePosition++
                return
            }
            emitNewline(writer, sourcePosition)
            pendingCr = false
        }
        when (ch) {
            '\r' -> pendingCr = true
            '\n' -> emitNewline(writer, sourcePosition + 1)
            else -> emitText(ch, writer)
        }
        sourcePosition++
    }

    private fun emitText(ch: Char, writer: OutputStreamWriter) {
        appendChunk(ch, writer)
        outputChars++
        outputBytes += counter.add(ch)
        if (!counter.hasPending) recordCheckpoint()
        line.feed(ch)
    }

    private fun emitNewline(writer: OutputStreamWriter, nextSource: Int) {
        endLine()
        appendChunk('\n', writer)
        outputChars++
        outputBytes += counter.add('\n').toLong()
        recordCheckpoint()
        lineStartChar = outputChars
        lineStartByte = outputBytes
        lineStartSource = nextSource
        line.reset()
    }

    private fun finishLine() {
        if (lineStartChar <= outputChars) endLine()
    }

    private fun endLine() {
        chapters.onLine(
            line.heading(), line.visible(), lineStartChar, lineStartByte, lineStartSource,
        )
    }

    private fun chapterMeta(): List<TxtChapterMeta>? =
        chapters.finish(outputChars, outputBytes, sourceChars)

    private fun recordCheckpoint() {
        if (outputChars < nextCheckpoint) return
        checkpoints.add(TxtCharCheckpoint(outputChars, outputBytes))
        nextCheckpoint = outputChars + CHECKPOINT_CHARS
    }

    private fun appendChunk(ch: Char, writer: OutputStreamWriter) {
        chunk[chunkLength++] = ch
        if (chunkLength == chunk.size) {
            writer.write(chunk, 0, chunkLength)
            chunkLength = 0
        }
    }

    private fun flushChunk(writer: OutputStreamWriter) {
        if (chunkLength == 0) return
        writer.write(chunk, 0, chunkLength)
        chunkLength = 0
    }

    private fun skipFully(input: InputStream, count: Int): Boolean {
        var remaining = count.toLong()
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

    private companion object {
        const val CHECKPOINT_CHARS = 64 * 1024
        const val AUTHOR_PREFIX = 3000
        val AUTHOR = Regex("(?:作者|著者)[:：\\s]*([^\\n\\r]{1,30})")
    }
}
