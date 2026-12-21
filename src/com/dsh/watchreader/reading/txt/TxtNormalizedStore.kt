package com.dsh.watchreader.reading.txt

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CancellationException

/** 规范化正文的随机读取入口；所有字节/字符范围都来自持久化索引。 */
internal class TxtNormalizedStore(
    private val body: File,
    private val index: TxtChapterIndex,
) {
    fun chapter(chapterIndex: Int): TxtChapterMeta {
        val chapter = index.chapters.getOrNull(chapterIndex) ?: throw IndexOutOfBoundsException(
            "TXT chapter $chapterIndex",
        )
        return chapter
    }

    fun reader(byteStart: Long, byteEnd: Long): Reader {
        require(byteStart >= 0L && byteEnd >= byteStart && byteEnd <= index.normalizedBytes)
        val input = FileInputStream(body)
        try {
            val bounded = BoundedInputStream(input, byteStart, byteEnd - byteStart)
            val bufferSize = minOf(
                IO_BUFFER_BYTES.toLong(),
                (byteEnd - byteStart).coerceAtLeast(1L),
            ).toInt()
            return InputStreamReader(
                BufferedInputStream(bounded, bufferSize),
                decoder(),
            )
        } catch (error: Throwable) {
            runCatching { input.close() }
            throw error
        }
    }

    /**
     * 用 64K 字符检查点随机起读，按字符读取一段正文。
     *
     * 调用方应把 [maxChars] 控制在章节分块上限内；不会为了读取章节末尾而从
     * 文件开头重新解码整本书。读取会在索引声明的字符数或规范化文件末尾停止，
     * 文件在打开后被截断时抛出 [IOException]，而不是静默返回半段正文。
     */
    fun readChars(startChar: Int, maxChars: Int): String {
        if (startChar < 0 || startChar >= index.normalizedChars || maxChars <= 0) return ""
        val count = minOf(
            maxChars,
            MAX_CHUNK_CHARS,
            index.normalizedChars - startChar,
        )
        return readRange(
            startChar = startChar,
            count = count,
            minChar = 0,
            minByte = 0L,
            charLimit = startChar + count,
            maxByte = index.normalizedBytes,
        )
    }

    /** 按章节内字符偏移读取一块正文；只解码章节范围内检查点到目标，不从头扫整本书。 */
    fun readChapterChars(chapterIndex: Int, offset: Int, maxChars: Int): String {
        val chapter = index.chapters.getOrNull(chapterIndex) ?: return ""
        if (offset < 0 || maxChars <= 0) return ""
        val startLong = chapter.charStart.toLong() + offset
        if (startLong >= chapter.charEnd) return ""
        val start = startLong.toInt()
        val count = minOf(
            maxChars.toLong(),
            MAX_CHUNK_CHARS.toLong(),
            chapter.charEnd.toLong() - startLong,
        ).toInt()
        return readRange(
            startChar = start,
            count = count,
            minChar = chapter.charStart,
            minByte = chapter.byteStart,
            charLimit = start + count,
            maxByte = chapter.byteEnd,
        )
    }

    fun byteLength(): Long = index.normalizedBytes

    /**
     * 从 [minChar]/[minByte] 之后的检查点起读，并只解码到目标字符附近的检查点。
     * [maxByte] 是章节或全书的硬边界，缓冲区不会越过它预读。
     */
    private fun readRange(
        startChar: Int,
        count: Int,
        minChar: Int,
        minByte: Long,
        charLimit: Int,
        maxByte: Long,
    ): String {
        if (Thread.currentThread().isInterrupted) throw CancellationException("TXT char read cancelled")
        val checkpoint = checkpointAtOrBefore(startChar)
        val useCheckpoint = checkpoint.charOffset >= minChar && checkpoint.byteOffset >= minByte
        val baseChar = if (useCheckpoint) checkpoint.charOffset else minChar
        val baseByte = if (useCheckpoint) checkpoint.byteOffset else minByte
        val after = checkpointAtOrAfter(charLimit)
        val byteEnd = minOf(maxByte, after?.byteOffset ?: maxByte)
        require(byteEnd >= baseByte) { "TXT 字符检查点与字节范围不一致" }
        val skip = startChar - baseChar
        return reader(baseByte, byteEnd).use { input ->
            val buffer = CharArray(minOf(READ_BUFFER_CHARS, maxOf(skip, count, 1)))
            var remainingSkip = skip
            while (remainingSkip > 0) {
                checkInterrupted()
                val requested = minOf(remainingSkip, buffer.size)
                val read = input.read(buffer, 0, requested)
                if (read < 0) throw truncated()
                remainingSkip -= read
            }
            val builder = StringBuilder(minOf(count, READ_BUFFER_CHARS))
            var remaining = count
            while (remaining > 0) {
                checkInterrupted()
                val requested = minOf(remaining, buffer.size)
                val read = input.read(buffer, 0, requested)
                if (read < 0) throw truncated()
                builder.append(buffer, 0, read)
                remaining -= read
            }
            builder.toString()
        }
    }

    private fun checkpointAtOrBefore(charOffset: Int): TxtCharCheckpoint {
        val checkpoints = index.checkpoints
        if (checkpoints.isEmpty()) return TxtCharCheckpoint(0, 0L)
        var low = 0
        var high = checkpoints.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (checkpoints[mid].charOffset <= charOffset) low = mid + 1 else high = mid
        }
        return checkpoints[maxOf(0, low - 1)]
    }

    /** 第一个字符坐标不早于 [charOffset] 的检查点；用于收紧输入流上界。 */
    private fun checkpointAtOrAfter(charOffset: Int): TxtCharCheckpoint? {
        val checkpoints = index.checkpoints
        var low = 0
        var high = checkpoints.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (checkpoints[mid].charOffset < charOffset) low = mid + 1 else high = mid
        }
        return checkpoints.getOrNull(low)
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("TXT char read cancelled")
    }

    private fun truncated(): IOException = IOException("TXT 规范化文件被截断")

    private fun decoder() = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    /**
     * 只允许读取声明的字节区间。预先用 read 补足 skip，避免某些文件系统 skip 返回
     * 比请求少时把文件位置留在区间外；一旦源文件提前结束，抛 IOException。
     */
    private class BoundedInputStream(
        input: InputStream,
        start: Long,
        private var remaining: Long,
    ) : InputStream() {
        private val source = input
        private var closed = false

        init {
            try {
                skipFully(start)
            } catch (error: Throwable) {
                runCatching { source.close() }
                throw error
            }
        }

        override fun read(): Int {
            checkOpen()
            if (remaining <= 0L) return -1
            val value = source.read()
            if (value < 0) throw truncated()
            remaining--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            checkOpen()
            if (offset < 0 || length < 0 || length > buffer.size - offset) {
                throw IndexOutOfBoundsException("offset=$offset length=$length size=${buffer.size}")
            }
            if (length == 0) return 0
            if (remaining <= 0L) return -1
            val read = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (read < 0) throw truncated()
            if (read > 0) remaining -= read
            return read
        }

        override fun skip(amount: Long): Long {
            checkOpen()
            if (amount <= 0L) return 0L
            val target = minOf(amount, remaining)
            var skipped = 0L
            while (skipped < target) {
                checkInterrupted()
                val step = source.skip(target - skipped)
                if (step > 0L) {
                    skipped += step
                    continue
                }
                if (source.read() < 0) throw truncated()
                skipped++
            }
            remaining -= skipped
            return skipped
        }

        override fun close() {
            if (closed) return
            closed = true
            source.close()
        }

        private fun skipFully(count: Long) {
            var left = count
            while (left > 0L) {
                checkInterrupted()
                val skipped = source.skip(left)
                if (skipped > 0L) {
                    left -= skipped
                    continue
                }
                if (source.read() < 0) throw IOException("TXT 规范化文件被截断")
                left--
            }
        }

        private fun checkOpen() {
            if (closed) throw IOException("TXT 输入流已关闭")
        }

        private fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) throw CancellationException("TXT char read cancelled")
        }

        private fun truncated(): IOException = IOException("TXT 规范化文件被截断")
    }

    private companion object {
        const val MAX_CHUNK_CHARS = 256 * 1024
        const val IO_BUFFER_BYTES = 64 * 1024
        const val READ_BUFFER_CHARS = 8 * 1024
    }
}
