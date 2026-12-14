package com.dsh.watchreader.reading

import com.dsh.watchreader.Block
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.Limits
import java.util.concurrent.CancellationException

/** 把原文 `[start, end)` 按行切成可见文本块；空行不占 offset。 */
internal object TxtBlockReader {
    const val TOO_LONG = "本章内容超过阅读器上限，已截断"

    fun read(text: String, start: Int, end: Int): Chapter {
        val chapter = Chapter()
        var position = start
        while (position < end) {
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("TXT chapter read cancelled")
            }
            if (chapter.chars >= Limits.MAX_CHAPTER_CHARS ||
                chapter.blocks.size >= Limits.MAX_CHAPTER_BLOCKS
            ) {
                chapter.error = TOO_LONG
                break
            }
            var lineEnd = text.indexOf('\n', position)
            if (lineEnd < 0 || lineEnd > end) lineEnd = end
            var from = position
            while (from < lineEnd && text[from] <= ' ') from++
            var to = lineEnd
            while (to > from && text[to - 1] <= ' ') to--
            if (to > from) {
                val remaining = Limits.MAX_CHAPTER_CHARS - chapter.chars
                val length = minOf(to - from, remaining)
                val line = text.substring(from, from + length)
                chapter.blocks.add(Block.text(line))
                chapter.chars += line.length
                if (length < to - from) {
                    chapter.error = TOO_LONG
                    break
                }
            }
            position = lineEnd + 1
        }
        return chapter
    }
}
