package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.Block
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.reading.TxtBlockReader
import java.util.concurrent.CancellationException

/**
 * 从规范化文件按章节字节范围读取。
 *
 * 每次只解码当前字节区间；章节正文不会先拼成一整份 String，只有最终 Block
 * 文本。超长章节仍按旧 [Limits.MAX_CHAPTER_CHARS] / [Limits.MAX_CHAPTER_BLOCKS]
 * 截断，避免排版层收到不可控的大章节。
 */
internal class TxtChapterReader(private val store: TxtNormalizedStore) {
    fun read(chapterIndex: Int): Chapter {
        val meta = store.chapter(chapterIndex)
        val chapter = Chapter().apply {
            title = meta.title
            weight = meta.sourceCharEnd - meta.sourceCharStart
        }
        val reader = store.reader(meta.byteStart, meta.byteEnd)
        try {
            readInto(reader, chapter)
        } finally {
            reader.close()
        }
        return chapter
    }

    private fun readInto(reader: java.io.Reader, chapter: Chapter) {
        val line = LineBuffer()
        line.reset(Limits.MAX_CHAPTER_CHARS)
        val buffer = CharArray(16 * 1024)
        var limitReached = false
        var stop = false
        while (!stop) {
            if (Thread.currentThread().isInterrupted) throw CancellationException("TXT chapter read cancelled")
            val read = reader.read(buffer)
            if (read < 0) break
            if (limitReached) {
                chapter.error = TxtBlockReader.TOO_LONG
                stop = true
                break
            }
            var index = 0
            while (index < read) {
                if (Thread.currentThread().isInterrupted) throw CancellationException("TXT chapter read cancelled")
                if (limitReached) {
                    chapter.error = TxtBlockReader.TOO_LONG
                    stop = true
                    break
                }
                val ch = buffer[index++]
                if (ch == '\n') {
                    addLine(chapter, line.text())
                    line.reset(Limits.MAX_CHAPTER_CHARS - chapter.chars)
                    if (chapter.chars >= Limits.MAX_CHAPTER_CHARS ||
                        chapter.blocks.size >= Limits.MAX_CHAPTER_BLOCKS
                    ) {
                        limitReached = true
                    }
                } else {
                    line.feed(ch)
                    if (line.truncated) {
                        val text = line.text()
                        if (text.isNotEmpty()) addBlock(chapter, text)
                        chapter.error = TxtBlockReader.TOO_LONG
                        stop = true
                        break
                    }
                }
            }
        }
        if (!stop && line.hasText()) addLine(chapter, line.text())
    }

    private fun addLine(chapter: Chapter, text: String) {
        if (text.isNotEmpty()) addBlock(chapter, text)
    }

    private fun addBlock(chapter: Chapter, text: String) {
        chapter.blocks.add(Block.text(text))
        chapter.chars += text.length
    }

    private class LineBuffer {
        private val text = StringBuilder()
        private var pendingSpaces = 0
        private var limit = 0
        private var started = false
        var truncated = false
            private set

        fun reset(limit: Int) {
            text.setLength(0)
            pendingSpaces = 0
            this.limit = maxOf(0, limit)
            started = false
            truncated = false
        }

        fun feed(ch: Char) {
            if (!started) {
                if (ch <= ' ') return
                started = true
                if (limit > 0) text.append(ch) else truncated = true
                return
            }
            if (ch <= ' ') {
                pendingSpaces++
                return
            }
            val allowed = limit - text.length
            if (allowed <= 0) {
                truncated = true
                return
            }
            val spaces = minOf(pendingSpaces, allowed)
            repeat(spaces) { text.append(' ') }
            pendingSpaces -= spaces
            if (text.length >= limit) {
                truncated = true
                return
            }
            text.append(ch)
        }

        fun hasText(): Boolean = text.isNotEmpty()

        fun text(): String = text.toString()
    }
}
