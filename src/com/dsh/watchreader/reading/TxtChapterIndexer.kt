package com.dsh.watchreader.reading

/** TXT 章节索引：标题、每章原文起点和卷归属。 */
internal class ChapterIndex(
    val titles: Array<String>,
    val starts: IntArray,
    val volumeHeaders: BooleanArray = BooleanArray(titles.size),
    val volumeIndexes: IntArray = IntArray(titles.size) { -1 },
) {
    val volumeCount: Int = volumeHeaders.count { it }
}

/** 按行扫描建立章节索引；标题规则在 [TxtChapterRules]。 */
internal object TxtChapterIndexer {
    /** 章节数上限：明显是目录/损坏文件时退回固定分段，避免为每行建一章。 */
    private const val MAX_CHAPTERS = 20_000
    private const val FALLBACK_SEGMENT = 4000

    internal fun buildChapters(text: String): ChapterIndex {
        val starts = ArrayList<Int>()
        val names = ArrayList<String>()
        val volumeCandidates = ArrayList<Boolean>()
        var lineStart = 0
        val length = text.length
        while (lineStart <= length) {
            val newline = text.indexOf('\n', lineStart)
            val lineEnd = if (newline < 0) length else newline
            val heading = TxtChapterRules.matchHeading(text, lineStart, lineEnd)
            if (heading != null) {
                starts.add(lineStart)
                names.add(heading.title)
                volumeCandidates.add(heading.volume)
                if (starts.size >= MAX_CHAPTERS) break
            }
            if (newline < 0) break
            lineStart = newline + 1
        }
        // 只识别到 1 个标记且位置很靠后：多半是正文里的假标题，继续固定分段。
        val onlyLateMarker = starts.size == 1 && starts[0] > 0 && starts[0].toLong() * 20L > length
        if (starts.isEmpty() || starts.size >= MAX_CHAPTERS || onlyLateMarker) {
            return fixedSegments(text)
        }
        if (starts.first() != 0) {
            starts.add(0, 0)
            names.add(0, "开始")
            volumeCandidates.add(0, false)
        }
        val assignment = TxtVolumeRules.assign(volumeCandidates.toBooleanArray())
        return ChapterIndex(
            names.toTypedArray(),
            starts.toIntArray(),
            assignment.volumeHeaders,
            assignment.volumeIndexes,
        )
    }

    private fun fixedSegments(text: String): ChapterIndex {
        val starts = ArrayList<Int>()
        val names = ArrayList<String>()
        var boundary = 0
        while (boundary < text.length) {
            var start = boundary
            if (boundary > 0) {
                val newline = text.indexOf('\n', maxOf(0, boundary - 400))
                if (newline in boundary - 400 until boundary + 400) start = newline + 1
            }
            starts.lastOrNull()?.let { start = maxOf(start, it + 1) }
            if (start < text.length) {
                starts.add(start)
                names.add("第 ${starts.size} 段")
            }
            boundary += FALLBACK_SEGMENT
        }
        if (starts.isEmpty()) {
            starts.add(0)
            names.add("正文")
        }
        return ChapterIndex(names.toTypedArray(), starts.toIntArray())
    }

    /**
     * 与 chapter() 完全相同的可见文本口径：按行去掉首尾空白，空行不计。
     * 一次顺序扫描整本书，不创建子串；章节数与内存都与书大小线性相关。
     */
    internal fun countVisibleChars(text: String, starts: IntArray, ends: IntArray): IntArray {
        val counts = IntArray(starts.size)
        for (index in starts.indices) {
            val end = ends[index]
            var position = starts[index]
            var count = 0
            while (position < end) {
                var lineEnd = text.indexOf('\n', position)
                if (lineEnd < 0 || lineEnd > end) lineEnd = end
                var from = position
                while (from < lineEnd && text[from] <= ' ') from++
                var to = lineEnd
                while (to > from && text[to - 1] <= ' ') to--
                count += to - from
                position = lineEnd + 1
            }
            counts[index] = count
        }
        return counts
    }

}
