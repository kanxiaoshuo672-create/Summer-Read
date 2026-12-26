package com.dsh.watchreader.epub

import java.io.InputStream
import java.util.Locale

/**
 * 流式统计 XHTML 正文字符：跳过标签、head/style/script、SVG 与脚注目标。
 *
 * 与正文解析保持相同的“可见文本”口径，但不构造 Block/Spannable，因此可以在
 * host JVM 对大小写、实体和跳过规则做回归。脚注目标不参与阅读进度，必须与
 * EpubContentParser 的排除规则保持一致。
 */
internal object EpubTextCounter {
    private const val TAG_LIMIT = 1024
    private val ATTRIBUTE = Regex("""((?:epub:)?type|class|role)\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val SKIP_TAGS = setOf("style", "script", "head", "svg")
    private val VOID_TAGS = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param",
        "source", "track", "wbr",
    )

    fun count(input: InputStream, checkCancelled: () -> Unit = {}): Long {
        val reader = input.reader(Charsets.UTF_8).buffered(8192)
        val buffer = CharArray(8192)
        val tag = StringBuilder(64)
        var count = 0L
        var inTag = false
        var skipping = false
        var skipDepth = 0
        var footnoteDepth = 0
        var inEntity = false
        var entityChars = 0
        while (true) {
            checkCancelled()
            val read = reader.read(buffer)
            if (read <= 0) break
            for (i in 0 until read) {
                val ch = buffer[i]
                if (inTag) {
                    if (ch == '>') {
                        val raw = tag.toString().trim()
                        val closing = raw.startsWith("/")
                        val content = raw.removePrefix("/").trim()
                        val selfClosing = content.endsWith("/")
                        val name = content.removeSuffix("/").trim()
                            .substringBefore(' ')
                            .substringBefore('\t')
                            .substringBefore('\n')
                            .substringBefore('\r')
                            .lowercase(Locale.ROOT)
                        if (closing) {
                            if (footnoteDepth > 0) {
                                footnoteDepth--
                            } else if (skipping) {
                                skipDepth--
                                if (skipDepth <= 0) {
                                    skipDepth = 0
                                    skipping = false
                                }
                            }
                        } else if (!selfClosing && name !in VOID_TAGS) {
                            when {
                                footnoteDepth > 0 -> footnoteDepth++
                                skipping -> skipDepth++
                                name in SKIP_TAGS -> {
                                    skipping = true
                                    skipDepth = 1
                                }
                                isFootnoteTarget(raw) -> footnoteDepth = 1
                            }
                        }
                        inTag = false
                        tag.setLength(0)
                    } else if (tag.length < TAG_LIMIT) {
                        tag.append(ch)
                    }
                    continue
                }
                if (skipping || footnoteDepth > 0) {
                    if (ch == '<') {
                        inTag = true
                        tag.setLength(0)
                    }
                    continue
                }
                when {
                    ch == '<' -> {
                        inTag = true
                        tag.setLength(0)
                    }
                    ch == '&' -> {
                        inEntity = true
                        entityChars = 0
                    }
                    inEntity -> {
                        entityChars++
                        if (ch == ';') {
                            inEntity = false
                            count++
                        } else if (ch.isWhitespace() || entityChars > 10) {
                            inEntity = false
                        }
                    }
                    !ch.isWhitespace() -> count++
                }
            }
        }
        return count
    }

    /**
     * Footnote targets and containers are skipped as a subtree. href/noteref links are
     * deliberately not matched: the clickable marker itself must still count as body text.
     */
    private fun isFootnoteTarget(raw: String): Boolean {
        val lower = raw.lowercase(Locale.ROOT)
        if (!lower.contains("footnote") && !lower.contains("endnote") && !lower.contains("rearnote")) {
            return false
        }
        for (match in ATTRIBUTE.findAll(raw)) {
            val name = match.groupValues[1].lowercase(Locale.ROOT)
            if (name != "class" && name != "role" && name != "type" && name != "epub:type") continue
            val value = match.groupValues[2].lowercase(Locale.ROOT)
            if (value.contains("noteref") || value.contains("footnote-ref") ||
                value.contains("endnote-ref") || value.contains("footnoteref")
            ) continue
            if (value.contains("footnote") || value.contains("endnote") ||
                value.contains("rearnote") || value.contains("doc-note")
            ) return true
        }
        return false
    }
}
