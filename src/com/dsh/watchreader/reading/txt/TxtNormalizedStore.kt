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
        val input = BoundedInputStream(FileInputStream(body), byteStart, byteEnd - byteStart)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        return InputStreamReader(BufferedInputStream(input, 64 * 1024), decoder)
    }

    /**
     * 用 64K 字符检查点随机起读，按字符读取一段正文。
     *
     * 调用方应把 [maxChars] 控制在章节分块上限内；不会为了读取章节末尾而从
     * 文件开头重新解码整本书。
     */
    fun readChars(startChar: Int, maxChars: Int): String {
        if (startChar < 0 || startChar >= index.normalizedChars || maxChars <= 0) return ""
        val checkpoint = checkpointAtOrBefore(startChar)
        val input = reader(checkpoint.byteOffset, index.normalizedBytes)
        try {
            var skip = startChar - checkpoint.charOffset
            val skipBuffer = CharArray(8 * 1024)
            while (skip > 0) {
                if (Thread.currentThread().isInterrupted) throw CancellationException("TXT char read cancelled")
                val read = input.read(skipBuffer, 0, minOf(skip, skipBuffer.size))
                if (read < 0) return ""
                skip -= read
            }
            val limit = minOf(maxChars, MAX_CHUNK_CHARS)
            val builder = StringBuilder(minOf(limit, 64 * 1024))
            val buffer = CharArray(8 * 1024)
            var remaining = limit
            while (remaining > 0) {
                if (Thread.currentThread().isInterrupted) throw CancellationException("TXT char read cancelled")
                val read = input.read(buffer, 0, minOf(remaining, buffer.size))
                if (read < 0) break
                builder.append(buffer, 0, read)
                remaining -= read
            }
            return builder.toString()
        } finally {
            input.close()
        }
    }

    /** 按章节内字符偏移读取一块正文；只解码附近检查点到目标，不从头扫整本书。 */
    fun readChapterChars(chapterIndex: Int, offset: Int, maxChars: Int): String {
        val chapter = index.chapters.getOrNull(chapterIndex) ?: return ""
        if (offset < 0 || maxChars <= 0) return ""
        val start = chapter.charStart.toLong() + offset
        if (start >= chapter.charEnd) return ""
        return readChars(start.toInt(), minOf(maxChars, chapter.charEnd - start.toInt()))
    }

    fun byteLength(): Long = index.normalizedBytes

    private fun checkpointAtOrBefore(charOffset: Int): TxtCharCheckpoint {
        var low = 0
        var high = index.checkpoints.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (index.checkpoints[mid].charOffset <= charOffset) low = mid + 1 else high = mid
        }
        return index.checkpoints[maxOf(0, low - 1)]
    }

    private class BoundedInputStream(
        input: InputStream,
        start: Long,
        private var remaining: Long,
    ) : InputStream() {
        private val source = input
        private var position = 0L

        init {
            skipFully(start)
        }

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val value = source.read()
            if (value >= 0) {
                remaining--
                position++
            }
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0L || length <= 0) return -1
            val read = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (read > 0) {
                remaining -= read
                position += read
            }
            return read
        }

        override fun skip(amount: Long): Long {
            val skipped = source.skip(minOf(amount, remaining))
            if (skipped > 0) {
                remaining -= skipped
                position += skipped
            }
            return skipped
        }

        override fun close() {
            source.close()
        }

        private fun skipFully(count: Long) {
            var left = count
            while (left > 0) {
                val skipped = source.skip(left)
                if (skipped > 0) {
                    left -= skipped
                    continue
                }
                if (source.read() < 0) throw IOException("TXT 规范化文件被截断")
                left--
            }
        }
    }

    private companion object {
        const val MAX_CHUNK_CHARS = 256 * 1024
    }
}
