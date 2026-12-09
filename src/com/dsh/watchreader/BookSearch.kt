package com.dsh.watchreader

import java.io.IOException

/** Results use the same block character coordinates as ReaderView. */
internal object BookSearch {
    const val LIMIT = 200

    fun interface Cancelled {
        fun get(): Boolean
    }

    class Result(
        @JvmField val chapter: Int,
        @JvmField val offset: Int,
        @JvmField val length: Int,
        @JvmField val title: String?,
        @JvmField val snippet: String?
    )

    @JvmStatic
    @Throws(IOException::class)
    fun search(book: Book?, query: String, cancelled: Cancelled?): MutableList<Result> {
        val results = ArrayList<Result>()
        if (query.trim { it <= ' ' }.isEmpty()) return results
        var ch = 0
        while (ch < book!!.chapterCount() && !cancelled!!.get()) {
            val title = book.chapterTitle(ch)
            if (indexOf(title, query, 0) >= 0) {
                results.add(Result(ch, 0, 0, title, "章节标题 · $title"))
            }
            if (results.size >= LIMIT) break
            val chapter = book.chapter(ch)
            val text = StringBuilder(chapter.chars.coerceIn(16, 262144))
            for (block in chapter.blocks) {
                if (cancelled.get()) return results
                if (block.type == Block.TEXT || block.type == Block.HEADING) {
                    val content = block.text
                    if (content != null) text.append(content)
                }
            }
            val source = text.toString()
            var from = 0
            while (from <= source.length - query.length && !cancelled.get()) {
                val hit = indexOf(source, query, from, cancelled)
                if (hit < 0) break
                var start = maxOf(0, hit - 14)
                var end = minOf(source.length, hit + query.length + 24)
                if (start > 0 && Character.isLowSurrogate(source[start])) start--
                if (end < source.length && Character.isLowSurrogate(source[end])) end++
                val snippet = (if (start > 0) "…" else "") + source.substring(start, end).replace('\n', ' ') +
                    (if (end < source.length) "…" else "")
                results.add(Result(ch, hit, query.length, title, snippet))
                if (results.size >= LIMIT) return results
                from = hit + 1
            }
            ch++
        }
        return results
    }

    // regionMatches preserves UTF-16 offsets even for case mappings that change length.
    @JvmStatic fun indexOf(text: String, query: String, from: Int): Int = indexOf(text, query, from, null)

    @JvmStatic fun indexOf(text: String, query: String, from: Int, cancelled: Cancelled?): Int {
        for (i in from..(text.length - query.length)) {
            if ((i and 1023) == 0 && cancelled != null && cancelled.get()) return -1
            if (text.regionMatches(i, query, 0, query.length, ignoreCase = true)) return i
        }
        return -1
    }
}
