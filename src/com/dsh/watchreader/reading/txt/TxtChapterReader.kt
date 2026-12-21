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
 * 文本。字符上限来自用户设置（默认 8000 字），Block 上限仍沿用旧值；两者都
 * 避免排版层收到不可控的大章节。
 *
 * 行首行尾沿用旧 [TxtBlockReader] 的 ASCII 空白裁剪口径：行内空格、Tab 和
 * 非 ASCII 空白原样保留；行尾空白只在大缓冲中暂存，真正提交时按已确认的可见
 * 结尾裁剪，因此不会因为一行末尾有大量空格而误判截断。
 */
internal class TxtChapterReader(private val store: TxtNormalizedStore) {
    fun read(
        chapterIndex: Int,
        maxChapterChars: Int = Limits.TXT_CHAPTER_CHARS_DEFAULT,
    ): Chapter {
        val meta = store.chapter(chapterIndex)
        val charLimit = maxChapterChars.coerceIn(1, Limits.MAX_CHAPTER_CHARS)
        val chapter = Chapter().apply {
            title = meta.title
            weight = meta.sourceCharEnd - meta.sourceCharStart
        }
        store.reader(meta.byteStart, meta.byteEnd).use { reader ->
            readInto(reader, chapter, charLimit)
        }
        return chapter
    }

    private fun readInto(reader: java.io.Reader, chapter: Chapter, charLimit: Int) {
        val line = LineBuffer()
        line.reset(charLimit)
        val buffer = CharArray(16 * 1024)
        var limitReached = false
        while (true) {
            checkInterrupted()
            val read = reader.read(buffer)
            if (read < 0) break
            var index = 0
            while (index < read) {
                checkInterrupted()
                if (limitReached) {
                    chapter.error = TxtBlockReader.TOO_LONG
                    return
                }
                val ch = buffer[index++]
                if (ch == '\n') {
                    addLine(chapter, line.text())
                    line.reset(charLimit - chapter.chars)
                    limitReached = chapter.chars >= charLimit ||
                        chapter.blocks.size >= Limits.MAX_CHAPTER_BLOCKS
                } else {
                    line.feed(ch)
                    if (line.truncated) {
                        val text = line.text()
                        if (text.isNotEmpty()) addBlock(chapter, text)
                        chapter.error = TxtBlockReader.TOO_LONG
                        return
                    }
                }
            }
        }
        // 只有文件在下一次读之前结束才不报超限；与旧实现“还有下一行才提示”一致。
        if (!limitReached && line.hasText()) addLine(chapter, line.text())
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
     * 行内空白兼容性，又不会为超长尾随空白再分配一个额外缓冲。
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
}
