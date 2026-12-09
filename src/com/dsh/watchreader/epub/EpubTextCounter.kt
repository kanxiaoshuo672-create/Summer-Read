package com.dsh.watchreader.epub

import java.io.InputStream
import java.util.Locale

/**
 * 流式统计 XHTML 正文字符：跳过标签、head/style/script 与空白，实体按 1 字计。
 *
 * 与正文解析保持相同的“可见文本”口径，但不构造 Block/Spannable，因此可以在
 * host JVM 对大小写、实体和跳过规则做回归。
 */
internal object EpubTextCounter {
    fun count(input: InputStream, checkCancelled: () -> Unit = {}): Long {
        val reader = input.reader(Charsets.UTF_8).buffered(8192)
        val buffer = CharArray(8192)
        val tag = StringBuilder(12)
        var count = 0L
        var inTag = false
        var closing = false
        var skipping = false
        var inEntity = false
        var entityChars = 0
        while (true) {
            checkCancelled()
            val read = reader.read(buffer)
            if (read <= 0) break
            for (i in 0 until read) {
                val ch = buffer[i]
                if (inTag) {
                    when {
                        ch == '>' -> {
                            val name = tag.toString().lowercase(Locale.ROOT)
                            if (closing) {
                                if (skipping && (name == "style" || name == "script" || name == "head")) skipping = false
                            } else if (name == "style" || name == "script" || name == "head") {
                                skipping = true
                            }
                            inTag = false
                            closing = false
                            tag.setLength(0)
                        }
                        ch == '/' && tag.isEmpty() -> closing = true
                        ch.isLetterOrDigit() && tag.length < 12 -> tag.append(ch)
                    }
                    continue
                }
                if (skipping) {
                    if (ch == '<') {
                        inTag = true
                        closing = false
                        tag.setLength(0)
                    }
                    continue
                }
                when {
                    ch == '<' -> {
                        inTag = true
                        closing = false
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
}
