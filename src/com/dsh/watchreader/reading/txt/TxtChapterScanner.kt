package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.reading.TxtHeading
import com.dsh.watchreader.reading.TxtVolumeRules

/** 逐行累积章节范围与可见字数；没有可信标题时交给固定分段回退。 */
internal class TxtChapterScanner {
    private class Draft(
        val title: String,
        val charStart: Int,
        val byteStart: Long,
        val sourceStart: Int,
        var visibleChars: Int,
        val header: Boolean,
    )

    private val completed = ArrayList<TxtChapterMeta>()
    private var current: Draft? = null
    private var beforeFirstVisible = 0
    private var markerCount = 0
    private var firstMarkerStart = 0
    private var fallback = false

    fun onLine(
        heading: TxtHeading?,
        visibleChars: Int,
        charStart: Int,
        byteStart: Long,
        sourceStart: Int,
    ) {
        if (fallback) return
        if (heading == null) {
            current?.let { it.visibleChars += visibleChars } ?: run { beforeFirstVisible += visibleChars }
            return
        }
        startMarker(heading, visibleChars, charStart, byteStart, sourceStart)
    }

    private fun startMarker(
        heading: TxtHeading,
        visibleChars: Int,
        charStart: Int,
        byteStart: Long,
        sourceStart: Int,
    ) {
        val previous = current
        if (previous == null && charStart > 0) {
            completed.add(
                TxtChapterMeta(
                    "开始", 0L, byteStart, 0, charStart, 0, sourceStart, beforeFirstVisible,
                ),
            )
        } else if (previous != null) {
            completed.add(previous.finish(charStart, byteStart, sourceStart))
        }
        current = Draft(heading.title, charStart, byteStart, sourceStart, visibleChars, heading.volume)
        markerCount++
        if (markerCount == 1) firstMarkerStart = charStart
        if (markerCount >= MAX_CHAPTERS) fallback = true
    }

    fun finish(
        normalizedChars: Int,
        normalizedBytes: Long,
        sourceChars: Int,
    ): List<TxtChapterMeta>? {
        if (fallback) return null
        val last = current ?: return null
        completed.add(last.finish(normalizedChars, normalizedBytes, sourceChars))
        if (markerCount == 1 && firstMarkerStart > 0 && firstMarkerStart.toLong() * 20L > normalizedChars) {
            return null
        }
        return assignVolumes(completed)
    }

    private fun assignVolumes(chapters: List<TxtChapterMeta>): List<TxtChapterMeta> {
        val candidates = BooleanArray(chapters.size) { chapters[it].volumeHeader }
        if (candidates.none { it }) return chapters
        val assignment = TxtVolumeRules.assign(candidates)
        return chapters.mapIndexed { index, chapter ->
            chapter.copy(
                volumeHeader = assignment.volumeHeaders[index],
                volumeIndex = assignment.volumeIndexes[index],
            )
        }
    }

    private fun Draft.finish(
        endChar: Int,
        endByte: Long,
        endSource: Int,
    ) = TxtChapterMeta(
        title, byteStart, endByte, charStart, endChar, sourceStart, endSource, visibleChars,
        volumeIndex = -1, volumeHeader = header,
    )

    private companion object {
        const val MAX_CHAPTERS = 20_000
    }
}
