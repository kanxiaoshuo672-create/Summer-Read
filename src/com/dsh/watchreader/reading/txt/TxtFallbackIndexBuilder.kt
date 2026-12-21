package com.dsh.watchreader.reading.txt

import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.Reader

/**
 * 没有可信章节标题时的固定分段索引。
 *
 * 分段规则沿用旧实现（每 4000 字符向附近换行吸附），但会避开 UTF-16 代理对
 * 的中间位置，避免把 Emoji 拆成两个不成对的 code unit。只扫描规范化文件。
 */
internal object TxtFallbackIndexBuilder {
    private const val SEGMENT = 4000

    fun build(file: File, totalChars: Int, totalBytes: Long): List<TxtChapterMeta> {
        if (totalChars <= 0) {
            return listOf(TxtChapterMeta("正文", 0L, 0L, 0, 0, 0, 0, 0))
        }
        val starts = starts(file, totalChars)
        return metas(file, totalChars, totalBytes, starts)
    }

    private fun starts(file: File, totalChars: Int): List<Int> {
        val count = (totalChars - 1) / SEGMENT + 1
        val candidates = IntArray(count) { -1 }
        val splitsSurrogate = BooleanArray(count)
        open(file).use { reader ->
            var position = 0
            while (true) {
                if ((position and 0xFFFF) == 0 && Thread.currentThread().isInterrupted) {
                    throw java.util.concurrent.CancellationException("TXT fallback scan cancelled")
                }
                val value = reader.read()
                if (value < 0) break
                val ch = value.toChar()
                if (position > 0 && position % SEGMENT == 0 && ch.isLowSurrogate()) {
                    splitsSurrogate[position / SEGMENT] = true
                }
                if (ch == '\n') recordLineStart(candidates, position + 1, totalChars)
                position++
            }
        }
        return segmentStarts(candidates, splitsSurrogate, totalChars)
    }

    private fun recordLineStart(candidates: IntArray, lineStart: Int, totalChars: Int) {
        if (lineStart <= 0 || lineStart >= totalChars) return
        val boundary = ((lineStart + SEGMENT - 1) / SEGMENT) * SEGMENT
        if (boundary < SEGMENT || boundary >= totalChars) return
        if (lineStart < boundary - 399 || lineStart >= boundary + 400) return
        val index = boundary / SEGMENT
        if (index in candidates.indices && candidates[index] < 0) candidates[index] = lineStart
    }

    private fun segmentStarts(
        candidates: IntArray,
        splitsSurrogate: BooleanArray,
        totalChars: Int,
    ): List<Int> {
        val starts = ArrayList<Int>()
        var boundary = 0
        while (boundary < totalChars) {
            var start = boundary
            if (boundary > 0) {
                val index = boundary / SEGMENT
                start = when {
                    candidates.getOrNull(index)?.let { it >= 0 } == true -> candidates[index]
                    splitsSurrogate.getOrNull(index) == true -> boundary + 1
                    else -> boundary
                }
            }
            if (starts.isNotEmpty()) start = maxOf(start, starts.last() + 1)
            if (start < totalChars) starts.add(start)
            boundary += SEGMENT
        }
        return starts
    }

    private fun metas(
        file: File,
        totalChars: Int,
        totalBytes: Long,
        starts: List<Int>,
    ): List<TxtChapterMeta> {
        val result = ArrayList<TxtChapterMeta>(starts.size)
        val visible = VisibleState()
        val bytes = TxtUtf8Counter()
        var position = 0
        var bytePosition = 0L
        var segment = 0
        var segmentByteStart = 0L
        open(file).use { reader ->
            while (true) {
                if (Thread.currentThread().isInterrupted) {
                    throw java.util.concurrent.CancellationException("TXT fallback scan cancelled")
                }
                val value = reader.read()
                if (value < 0) break
                if (segment + 1 < starts.size && position == starts[segment + 1]) {
                    result.add(
                        visible.finishSegment(
                            segment + 1, starts[segment], position, segmentByteStart, bytePosition,
                        ),
                    )
                    segment++
                    segmentByteStart = bytePosition
                }
                val ch = value.toChar()
                if (ch == '\n') visible.endLine() else visible.feed(ch)
                bytePosition += bytes.add(ch)
                position++
            }
        }
        if (position != totalChars || bytePosition + bytes.finish() != totalBytes) {
            throw java.io.IOException("TXT 规范化文件长度与索引不一致")
        }
        result.add(
            visible.finishSegment(
                segment + 1, starts.getOrElse(segment) { 0 }, totalChars, segmentByteStart, totalBytes,
            ),
        )
        return result
    }

    private fun open(file: File): Reader =
        InputStreamReader(FileInputStream(file), Charsets.UTF_8)

    private class VisibleState {
        private var started = false
        private var charsSinceFirst = 0
        private var lineVisible = 0
        private var total = 0

        fun feed(ch: Char) {
            if (!started) {
                if (ch <= ' ') return
                started = true
                charsSinceFirst = 1
                lineVisible = 1
                return
            }
            charsSinceFirst++
            if (ch > ' ') lineVisible = charsSinceFirst
        }

        fun endLine() {
            if (started) total += lineVisible
            started = false
            charsSinceFirst = 0
            lineVisible = 0
        }

        fun finishSegment(
            order: Int,
            charStart: Int,
            charEnd: Int,
            byteStart: Long,
            byteEnd: Long,
        ): TxtChapterMeta {
            endLine()
            val visible = total
            total = 0
            return TxtChapterMeta(
                "第 $order 段", byteStart, byteEnd, charStart, charEnd, charStart, charEnd, visible,
            )
        }
    }
}
