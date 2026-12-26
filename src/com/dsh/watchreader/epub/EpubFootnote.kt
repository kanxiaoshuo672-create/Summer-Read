package com.dsh.watchreader.epub

/**
 * EPUB 脚注目标。
 *
 * [content] 是已经去除标签、保留段落换行的纯文本；[chapter] 是目标所在章节。
 * 打开脚注时由 ReaderView 填入 [returnChapter]/[returnOffset]，返回不会改变
 * 正文的已读进度。
 */
internal data class EpubFootnote(
    val id: String,
    val content: String,
    val chapter: Int,
    val returnChapter: Int = -1,
    val returnOffset: Int = -1,
)

/** Streams a footnote target into compact plain text without building a DOM. */
internal class EpubFootnoteCapture {
    private val text = StringBuilder()
    private var truncated = false

    fun append(raw: String?) {
        if (raw.isNullOrEmpty() || truncated) return
        for (ch in raw) {
            if (ch.isWhitespace()) {
                if (text.isNotEmpty() && text.last() != ' ' && text.last() != '\n') text.append(' ')
            } else {
                if (text.length >= MAX_FOOTNOTE_CHARS) {
                    truncated = true
                    break
                }
                text.append(ch)
            }
        }
    }

    fun paragraphBreak() {
        if (truncated) return
        if (text.isNotEmpty() && text.last() != '\n') text.append('\n')
    }

    fun finish(): String {
        if (text.isEmpty()) return ""
        val normalized = text.toString()
            .split('\n')
            .map { it.trim { ch -> ch <= ' ' } }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        return normalized.take(MAX_FOOTNOTE_CHARS).trim { it <= ' ' }
    }

    private companion object {
        const val MAX_FOOTNOTE_CHARS = 6000
    }
}
