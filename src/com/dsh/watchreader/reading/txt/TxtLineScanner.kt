package com.dsh.watchreader.reading.txt

import com.dsh.watchreader.reading.TxtChapterRules
import com.dsh.watchreader.reading.TxtHeading

/**
 * 单行扫描状态：同时统计可见字数与标题候选。
 *
 * 标题只保留前 40 个字符；超长行不会整行进入内存，也不会因为正文很长而误判。
 * 可见字数沿用旧 TxtBlockReader 的“去掉行首行尾 <= 空格的字符”口径。
 */
internal class TxtLineScanner {
    private val titleBuffer = StringBuilder(TxtChapterRules.MAX_TITLE_CHARS)
    private var titleStarted = false
    private var titleIndented = false
    private var titleChars = 0
    private var titleLastVisible = 0
    private var titleTooLong = false

    private var visibleStarted = false
    private var charsSinceFirst = 0
    private var visibleChars = 0

    fun feed(ch: Char) {
        updateVisible(ch)
        updateTitle(ch)
    }

    fun visible(): Int = visibleChars

    fun heading(): TxtHeading? {
        if (!titleStarted || titleTooLong) return null
        val length = titleLastVisible
        if (length < 2) return null
        return TxtChapterRules.matchHeading(
            titleBuffer.substring(0, length), 0, length, titleIndented,
        )
    }

    fun reset() {
        titleBuffer.setLength(0)
        titleStarted = false
        titleIndented = false
        titleChars = 0
        titleLastVisible = 0
        titleTooLong = false
        visibleStarted = false
        charsSinceFirst = 0
        visibleChars = 0
    }

    private fun updateVisible(ch: Char) {
        if (!visibleStarted) {
            if (ch <= ' ') return
            visibleStarted = true
            charsSinceFirst = 1
            visibleChars = 1
            return
        }
        charsSinceFirst++
        if (ch > ' ') visibleChars = charsSinceFirst
    }

    private fun updateTitle(ch: Char) {
        if (!titleStarted) {
            if (TxtChapterRules.isTitleIndent(ch)) {
                titleIndented = true
                return
            }
            titleStarted = true
        }
        if (titleChars < TxtChapterRules.MAX_TITLE_CHARS) {
            titleBuffer.append(ch)
        } else if (ch > ' ') {
            titleTooLong = true
        }
        if (ch > ' ') titleLastVisible = titleChars + 1
        titleChars++
    }
}
