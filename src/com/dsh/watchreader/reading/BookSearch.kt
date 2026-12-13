package com.dsh.watchreader.reading

import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import java.io.IOException

/**
 * 书内搜索：与 ReaderChapterLayout 使用完全相同的 Block 字符坐标。
 *
 * 结果偏移是章内可见文本的 UTF-16 code unit 下标，长度是 query 的 code unit
 * 长度（不是 code point），因此 Emoji 和代理对不会让高亮范围错位。
 *
 * 搜索按 Block 流式推进，只保留 query 长度左右的尾部用于跨段匹配，不再为每个
 * 章节先拼一份完整字符串。超长章节（整章一个 Block 或几十万字）不会在搜索时
 * 额外复制整章，也不会因为复制导致 OOM。
 */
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
        if (book == null || query.trim { it <= ' ' }.isEmpty()) return results
        val stop = cancelled ?: Cancelled { false }
        val matcher = Matcher(query, stop)
        var chapterIndex = 0
        while (chapterIndex < book.chapterCount() && !stop.get()) {
            val title = book.chapterTitle(chapterIndex)
            if (matcher.indexOf(title, 0) >= 0) {
                results.add(Result(chapterIndex, 0, 0, title, "章节标题 · $title"))
            }
            if (results.size >= LIMIT) break
            if (matcher.searchChapter(chapterIndex, book.chapter(chapterIndex), results)) return results
            chapterIndex++
        }
        return results
    }

    private class Matcher(private val query: String, private val cancelled: Cancelled) {
        private val length = query.length
        private val before = 14
        private val after = length + 24
        private val contextKeep = maxOf(48, length + 32)

        // 跨段窗口和上下文都复用，避免每个 Block 都产生 substring/StringBuilder。
        private val tail = StringBuilder()
        private val context = StringBuilder()
        private val window = StringBuilder()

        fun indexOf(text: String, from: Int): Int = BookSearch.indexOf(text, query, from, cancelled)

        /** @return true 表示结果已满或已取消，调用方立即停止。 */
        fun searchChapter(chapterIndex: Int, chapter: Chapter, results: MutableList<Result>): Boolean {
            var offsetBase = 0
            tail.setLength(0)
            context.setLength(0)
            var tailStart = 0
            for (block in chapter.blocks) {
                if (cancelled.get()) return true
                if (block.type != Block.TEXT && block.type != Block.HEADING) continue
                if (block.notice) continue
                val text = block.text?.toString() ?: continue
                if (text.isEmpty()) continue

                // 先匹配“上一段尾巴 + 本段开头”。命中起点在 tail 内，本段内部扫描
                // 看不到；顺序仍在本段内部命中之前。
                if (tail.isNotEmpty() && length > 1) {
                    val prefix = minOf(text.length, length - 1)
                    if (prefix > 0) {
                        window.setLength(0)
                        window.append(tail).append(text, 0, prefix)
                        var from = 0
                        while (from <= window.length - length) {
                            val hit = indexOf(window, from)
                            if (hit < 0) break
                            val base = context.toString()
                            val beforeTail = if (base.length > tail.length) {
                                base.substring(0, base.length - tail.length)
                            } else {
                                ""
                            }
                            val hasAfter = hit + after > window.length && text.length > prefix
                            results.add(
                                Result(
                                    chapterIndex, tailStart + hit, length, null,
                                    snippet(beforeTail + window, beforeTail.length + hit, beforeTail, hasAfter),
                                ),
                            )
                            if (results.size >= LIMIT) return true
                            from = hit + 1
                        }
                    }
                }

                var from = 0
                while (from <= text.length - length) {
                    val hit = indexOf(text, from)
                    if (hit < 0) break
                    val hasAfter = hit + after < text.length
                    results.add(
                        Result(chapterIndex, offsetBase + hit, length, null, snippet(text, hit, context, hasAfter)),
                    )
                    if (results.size >= LIMIT) return true
                    from = hit + 1
                }

                offsetBase += text.length
                updateSuffix(tail, text, length - 1)
                tailStart = offsetBase - tail.length
                updateSuffix(context, text, contextKeep)
            }
            return false
        }

        /**
         * 摘要最多取命中前 14、后 [after] 个 code unit。本段开头不够时从
         * `context`（上一段的尾巴）借；不会复制整段正文。
         */
        private fun snippet(text: String, hit: Int, context: CharSequence, hasAfter: Boolean): String {
            val start = hit - before
            if (start >= 0) {
                var from = start
                var to = minOf(text.length, hit + after)
                if (from > 0 && Character.isLowSurrogate(text[from])) from--
                if (to < text.length && Character.isLowSurrogate(text[to])) to++
                val body = text.substring(from, to).replace('\n', ' ')
                return (if (from > 0) "…" else "") + body + (if (hasAfter) "…" else "")
            }
            val prefixLength = minOf(context.length, -start)
            val prefix = if (prefixLength > 0) context.substring(context.length - prefixLength).toString() else ""
            var to = minOf(text.length, hit + after)
            if (to < text.length && Character.isLowSurrogate(text[to])) to++
            val body = text.substring(0, to).replace('\n', ' ')
            val hasBefore = context.length > prefixLength
            return (if (hasBefore) "…" else "") + prefix + body + (if (hasAfter) "…" else "")
        }

        private fun indexOf(text: CharSequence, from: Int): Int {
            if (length == 0) return from.coerceIn(0, text.length)
            val last = text.length - length
            if (from > last) return -1
            for (i in from..last) {
                if ((i and 1023) == 0 && cancelled.get()) return -1
                var matched = true
                for (offset in 0 until length) {
                    if (!sameIgnoreCase(text[i + offset], query[offset])) {
                        matched = false
                        break
                    }
                }
                if (matched) return i
            }
            return -1
        }
    }

    private fun sameIgnoreCase(left: Char, right: Char): Boolean =
        left == right ||
            Character.toUpperCase(left) == Character.toUpperCase(right) ||
            Character.toLowerCase(left) == Character.toLowerCase(right)

    /** 把 `buf + text` 的最后 [keep] 个字符写回复用的 [buf]。 */
    private fun updateSuffix(buf: StringBuilder, text: String, keep: Int) {
        if (keep <= 0) {
            buf.setLength(0)
            return
        }
        if (text.length >= keep) {
            buf.setLength(0)
            buf.append(text, text.length - keep, text.length)
            return
        }
        val keepExisting = keep - text.length
        if (buf.length > keepExisting) buf.delete(0, buf.length - keepExisting)
        buf.append(text)
    }

    // regionMatches preserves UTF-16 offsets even for case mappings that change length.
    @JvmStatic fun indexOf(text: String, query: String, from: Int): Int = indexOf(text, query, from, null)

    @JvmStatic fun indexOf(text: String, query: String, from: Int, cancelled: Cancelled?): Int {
        if (query.isEmpty()) return from.coerceIn(0, text.length)
        val last = text.length - query.length
        if (from > last) return -1
        for (i in from..last) {
            if ((i and 1023) == 0 && cancelled != null && cancelled.get()) return -1
            if (text.regionMatches(i, query, 0, query.length, ignoreCase = true)) return i
        }
        return -1
    }
}
