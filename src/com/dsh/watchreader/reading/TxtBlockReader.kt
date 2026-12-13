package com.dsh.watchreader.reading

import com.dsh.watchreader.Block
import com.dsh.watchreader.Chapter
import java.util.concurrent.CancellationException

/** 把原文 `[start, end)` 按行切成可见文本块；空行不占 offset。 */
internal object TxtBlockReader {
    fun read(text: String, start: Int, end: Int): Chapter {
        val chapter = Chapter()
        var position = start
        while (position < end) {
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("TXT chapter read cancelled")
            }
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
        return chapter
    }
}
