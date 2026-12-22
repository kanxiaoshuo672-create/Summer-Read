package com.dsh.watchreader.reading.txt

import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * 一个物理章节按可见字符拆段后，各段在规范化正文里的起点。
 *
 * 段起点落在某个可见字符上；段尾由“可见字数上限”决定，段与段之间可能在同一行
 * 中间切开。首段起点恒为 0，因此不需要为未超过阈值的章节建立任何映射。
 */
internal class TxtPartBounds(val limit: Int, private val rawStarts: IntArray) {
    fun rawStart(part: Int): Int {
        if (part < 0 || part >= rawStarts.size) throw IndexOutOfBoundsException("TXT part $part")
        return rawStarts[part]
    }
}

/** 只在首次进入超长章节的后续段时扫描一次章节正文，换取后续随机读段。 */
internal class TxtPartBoundsBuilder(private val store: TxtNormalizedStore) {
    fun build(chapterIndex: Int, meta: TxtChapterMeta, limit: Int): TxtPartBounds {
        val visible = meta.visibleChars.coerceAtLeast(0)
        val parts = if (visible == 0) 1 else ((visible.toLong() + limit - 1L) / limit).toInt()
        val starts = IntArray(parts)
        if (parts > 1) {
            scan(chapterIndex, meta, limit, starts)
        }
        return TxtPartBounds(limit, starts)
    }

    private fun scan(
        chapterIndex: Int,
        meta: TxtChapterMeta,
        limit: Int,
        starts: IntArray,
    ) {
        val rawLength = meta.charEnd - meta.charStart
        var position = 0
        var completedVisible = 0
        var nextPart = 1
        var target = limit
        var firstVisible = -1
        var lastVisibleEnd = -1

        fun finishLine() {
            val lineVisible = if (firstVisible < 0) 0 else lastVisibleEnd - firstVisible
            val lineStartVisible = completedVisible
            val lineEndVisible = lineStartVisible + lineVisible
            while (nextPart < starts.size && target < lineEndVisible) {
                if (target < lineStartVisible) {
                    throw IOException("TXT 章节分段与可见字数不一致")
                }
                starts[nextPart] = firstVisible + (target - lineStartVisible)
                nextPart++
                target = nextPart * limit
            }
            completedVisible = lineEndVisible
            firstVisible = -1
            lastVisibleEnd = -1
        }

        while (position < rawLength && nextPart < starts.size) {
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("TXT section scan cancelled")
            }
            val requested = minOf(CHUNK_CHARS, rawLength - position)
            val chunk = store.readChapterChars(chapterIndex, position, requested)
            if (chunk.isEmpty()) throw IOException("TXT 章节分段读取失败")
            var index = 0
            while (index < chunk.length && nextPart < starts.size) {
                val absolute = position + index
                val ch = chunk[index++]
                if (ch == '\n') {
                    finishLine()
                } else if (ch > ' ') {
                    if (firstVisible < 0) firstVisible = absolute
                    lastVisibleEnd = absolute + 1
                }
            }
            position += chunk.length
        }
        if (nextPart < starts.size) {
            finishLine()
            if (nextPart < starts.size) throw IOException("TXT 章节分段与可见字数不一致")
        }
    }

    private companion object {
        const val CHUNK_CHARS = 16 * 1024
    }
}
