package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.Block
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.reading.TxtBlockReader
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * 从规范化文件读取一个展示章节（物理章节的一段）。
 *
 * 段内的可见字数由调用方给出：超长物理章节会被 [TxtChapterSections] 拆成多段，
 * 每段最多 `maxChars` 个可见字符。这里按可见字数上限停止，不再把超出阈值当作
 * 错误；只有块数超过底层绝对保护时才保留旧的错误提示。
 *
 * 行首行尾仍按 ASCII 空白裁剪，行内空白原样保留。分段可能从一行中间开始，
 * 此时调用方传入的起点就是该行的一个可见字符，不会再次裁剪掉正文。
 */
internal class TxtChapterReader(private val store: TxtNormalizedStore) {
    fun readPart(
        chapterIndex: Int,
        title: String,
        startRaw: Int,
        maxChars: Int,
        weight: Int = 0,
    ): Chapter {
        val meta = store.chapter(chapterIndex)
        val limit = maxChars.coerceIn(1, Limits.MAX_CHAPTER_CHARS)
        val chapter = Chapter().apply {
            this.title = title
            this.weight = weight
        }
        val rawLength = meta.charEnd - meta.charStart
        if (startRaw >= rawLength || meta.visibleChars <= 0) return chapter
        readInto(chapter, chapterIndex, startRaw, rawLength, limit)
        return chapter
    }

    private fun readInto(
        chapter: Chapter,
        chapterIndex: Int,
        startRaw: Int,
        rawLength: Int,
        limit: Int,
    ) {
        val line = LineBuffer()
        line.reset(limit)
        // startRaw > 0 指向上一段之后的第一个可见字符，可能正好是行内空白。
        // 此时不能把它当作行首缩进裁掉，否则前后两段拼起来会少字符。
        if (startRaw > 0) line.markStarted()
        var position = startRaw
        var stopped = false
        while (!stopped && position < rawLength) {
            checkInterrupted()
            val requested = minOf(CHUNK_CHARS, rawLength - position)
            val chunk = store.readChapterChars(chapterIndex, position, requested)
            if (chunk.isEmpty()) throw IOException("TXT 章节分段读取失败")
            var index = 0
            while (index < chunk.length) {
                checkInterrupted()
                val ch = chunk[index++]
                if (ch == '\n') {
                    addLine(chapter, line.text())
                    if (chapter.blocks.size >= Limits.MAX_CHAPTER_BLOCKS) {
                        chapter.error = TxtBlockReader.TOO_LONG
                        stopped = true
                        break
                    }
                    if (chapter.chars >= limit) {
                        stopped = true
                        break
                    }
                    line.reset(limit - chapter.chars)
                } else {
                    line.feed(ch)
                    if (line.truncated) {
                        val text = line.text()
                        if (text.isNotEmpty()) addBlock(chapter, text)
                        stopped = true
                        break
                    }
                }
            }
            position += chunk.length
        }
        if (!stopped && line.hasText()) {
            addLine(chapter, line.text())
        }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("TXT chapter read cancelled")
    }

    private fun addLine(chapter: Chapter, text: String) {
        if (text.isNotEmpty()) addBlock(chapter, text)
    }

    private fun addBlock(chapter: Chapter, text: String) {
        chapter.blocks.add(Block.text(text))
        chapter.chars += text.length
    }

    /**
     * 一行文本的流式缓冲。最多保留传入 limit 个 UTF-16 code unit；行尾空白暂时
     * 保留在同一个缓冲中，提交时只截到最后一个可见字符，因此仍能保持旧实现的
     * 行内空白兼容性，又不会为超长尾随空白再分配一个额外长缓冲。
     */
    private class LineBuffer {
        private val text = StringBuilder()
        private var limit = 0
        private var trimmedLength = 0
        private var started = false
        private var trailingOverflow = false
        var truncated = false
            private set

        fun reset(limit: Int) {
            text.setLength(0)
            this.limit = maxOf(0, limit)
            trimmedLength = 0
            started = false
            trailingOverflow = false
            truncated = false
        }

        fun markStarted() {
            started = true
        }

        fun feed(ch: Char) {
            if (!started) {
                if (ch <= ' ') return
                started = true
                if (limit > 0) {
                    text.append(ch)
                    trimmedLength = 1
                } else {
                    truncated = true
                }
                return
            }
            if (ch <= ' ') {
                if (text.length < limit) text.append(ch) else trailingOverflow = true
                return
            }
            if (trailingOverflow || text.length >= limit) {
                trimmedLength = text.length
                truncated = true
                return
            }
            text.append(ch)
            trimmedLength = text.length
        }

        fun hasText(): Boolean = trimmedLength > 0

        fun text(): String =
            if (trimmedLength == text.length) text.toString() else text.substring(0, trimmedLength)
    }

    private companion object {
        const val CHUNK_CHARS = 16 * 1024
    }
}
