package com.dsh.watchreader.reading

import java.util.Locale

/**
 * TXT 章节标题规则。
 *
 * 只做“按行候选 + 首字快速过滤 + 手动扫描”，不对全文跑多行正则：
 * - 候选项先看缩进后的首字，绝大多数正文行在 O(1) 后返回；
 * - 数字只用 ASCII/全角/中文数字，避免 `\\d` 的 Unicode 差异；
 * - 标题长度、缩进、标点位置和叙述性后续文本用于压制“第一章讲述了……”这类正文。
 *
 * 支持的标题：第N章/节/回/卷/集/部/篇/话/節/册、卷N（含“卷之一”）、序章、序言、楔子、
 * 引子、前言、自序、后记、尾声、番外、终章、特别篇、外传，以及 Chapter / Part /
 * Volume / Episode 等英文标题。标题中可以包含常见中文标点；缩进的“第X节……”课堂
 * 节次、回合数和叙述句仍会被过滤。卷和章在同一行（第一卷 第一章）按一行标题处理，
 * 解析结果会用 [TxtHeading.volume] 标记它是否应作为卷分组标题。
 */
internal data class TxtHeading(val title: String, val volume: Boolean)

internal object TxtChapterRules {
    const val MAX_TITLE_CHARS = 40
    private const val MAX_CONCATENATED_TAIL = 20
    private const val MAX_NUMERALS = 10
    private const val NO_UNIT = '\u0000'

    private const val NUMERALS = "0123456789０１２３４５６７８９" +
        "零〇一二三四五六七八九十百千万两" +
        "壹贰叁肆伍陆柒捌玖拾佰仟萬"
    private const val UNITS = "章节回卷集部篇話话節册冊"
    /** 这些单位在正文中较少作为课节/卷册引用，允许缩进标题带标点。 */
    private const val STRONG_PUNCTUATION_UNITS = "章回话話"
    private const val FIXED_FIRST = "序楔引前后後尾番终終最特外自"
    private const val ENGLISH_FIRST = "CcVvEePpBbIiAaFf"

    private const val TITLE_PUNCTUATION = "。！？；，、…!?;,.．"
    private val VOLUME_END_PREFIXES = arrayOf(
        "也终于结束", "终于结束", "完本感言", "结束", "完结", "完本", "完毕",
        "后记", "后記", "尾声", "尾聲", "卷末", "卷尾", "感言", "总结",
        "完", "毕", "终", "終",
    )

    /** 固定标题词，按长度从长到短匹配，避免“前言”被“前”截断。 */
    private val FIXED = arrayOf(
        "最终章", "最終章", "特别篇", "特別篇", "序章", "序言", "序幕", "自序", "楔子", "引子",
        "前言", "后记", "后記", "尾声", "尾聲", "番外", "终章", "終章", "外传", "外傳",
    )

    /** 没有分隔符时，正文更常见的开头；真实标题很少这样写。 */
    private val NARRATIVE_STARTS = arrayOf(
        "讲述", "写道", "写到", "说的", "说明", "描写", "介绍", "主要", "内容", "剧情", "故事",
        "中", "里", "内", "的", "了", "是", "在", "从", "到", "把", "被", "将", "让", "使", "为",
        "有", "说", "讲", "课", "和", "会", "还", "报道", "下课", "上课", "晚自习", "早自习",
    )

    private val ENGLISH_FIXED = arrayOf(
        "prologue", "epilogue", "interlude", "prelude", "afterword", "foreword",
    )
    private val ENGLISH_NUMBERED = arrayOf(
        "chapter", "volume", "episode", "part", "book", "ch.", "ch",
    )

    /** 返回去掉首尾缩进的标题；不是标题返回 null。 */
    fun match(text: String, lineStart: Int, lineEnd: Int): String? =
        matchHeading(text, lineStart, lineEnd)?.title

    /** 返回标题及其“是否卷标题”标记；不是标题返回 null。 */
    fun matchHeading(text: String, lineStart: Int, lineEnd: Int): TxtHeading? {
        var from = lineStart
        var indented = false
        while (from < lineEnd && isTitleIndent(text[from])) {
            from++
            indented = true
        }
        return matchTrimmed(text, from, trimTitleEnd(text, from, lineEnd), indented)
    }

    /** 流式扫描已经去掉行首缩进时使用，保留“是否缩进”这一正文/标题信号。 */
    fun match(text: String, lineStart: Int, lineEnd: Int, indented: Boolean): String? =
        matchHeading(text, lineStart, lineEnd, indented)?.title

    /** 流式扫描版本；[indented] 表示原始行有行首缩进。 */
    fun matchHeading(text: String, lineStart: Int, lineEnd: Int, indented: Boolean): TxtHeading? {
        var from = lineStart
        while (from < lineEnd && isTitleIndent(text[from])) from++
        return matchTrimmed(text, from, trimTitleEnd(text, from, lineEnd), indented)
    }

    /** 行首缩进；TxtLineScanner 同步使用同一口径，避免新旧内核结果不一致。 */
    internal fun isTitleIndent(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\u3000' || ch == '\u00A0'

    private fun trimTitleEnd(text: String, from: Int, lineEnd: Int): Int {
        var to = lineEnd
        while (to > from && (text[to - 1] <= ' ' || isTitleIndent(text[to - 1]))) to--
        return to
    }

    private fun matchTrimmed(text: String, from: Int, to: Int, indented: Boolean): TxtHeading? {
        val length = to - from
        if (length < 2 || length > MAX_TITLE_CHARS) return null

        val first = text[from]
        val prefixEnd: Int
        val unit: Char
        var volume: Boolean
        when {
            first == '第' -> {
                val end = numberedPrefix(text, from, to) ?: return null
                prefixEnd = end
                unit = text[end - 1]
                volume = unit == '卷'
            }
            first == '卷' -> {
                prefixEnd = volumePrefix(text, from, to) ?: return null
                unit = '卷'
                volume = true
            }
            FIXED_FIRST.indexOf(first) >= 0 -> {
                prefixEnd = fixedPrefix(text, from, to) ?: return null
                unit = NO_UNIT
                volume = false
            }
            ENGLISH_FIRST.indexOf(first) >= 0 -> {
                val fixed = englishFixedPrefix(text, from, to)
                if (fixed >= 0) {
                    prefixEnd = fixed
                } else {
                    prefixEnd = englishNumberedPrefix(text, from, to) ?: return null
                }
                unit = NO_UNIT
                volume = false
            }
            else -> return null
        }
        if (volume && isVolumeEndNote(text, prefixEnd, to)) volume = false
        if (!plausibleTail(text, prefixEnd, to, unit, indented)) return null
        return TxtHeading(text.substring(from, to), volume)
    }

    /** “第X卷毕/后记/结束”等卷末说明不能把后面的卷归到新分组里。 */
    private fun isVolumeEndNote(text: String, from: Int, to: Int): Boolean {
        var start = from
        while (start < to && isTitleDecoration(text[start])) start++
        var end = to
        while (end > start && isTitleDecoration(text[end - 1])) end--
        if (start >= end) return false
        for (word in VOLUME_END_PREFIXES) {
            if (end - start < word.length) continue
            if (!text.regionMatches(start, word, 0, word.length)) continue
            val tail = start + word.length
            if (tail == end) return true
            if (isVolumeEndBoundary(text[tail])) return true
        }
        return false
    }

    private fun isTitleDecoration(ch: Char): Boolean =
        isTitleIndent(ch) || isSeparator(ch) || TITLE_PUNCTUATION.indexOf(ch) >= 0

    private fun isVolumeEndBoundary(ch: Char): Boolean =
        isTitleDecoration(ch) || ch == '了' || ch == '啦' || ch == '~' || ch == '～'

    private fun numberedPrefix(text: String, from: Int, to: Int): Int? {
        var index = from + 1
        var numerals = 0
        while (index < to) {
            val ch = text[index]
            if (isTitleIndent(ch)) {
                index++
                continue
            }
            if (numerals < MAX_NUMERALS && NUMERALS.indexOf(ch) >= 0) {
                index++
                numerals++
                continue
            }
            break
        }
        if (numerals == 0) return null
        while (index < to && isTitleIndent(text[index])) index++
        if (index >= to || UNITS.indexOf(text[index]) < 0) return null
        return index + 1
    }

    /** 卷一、卷 1、卷之一：卷号后必须还有数字，避免把“卷轴”等正文当标题。 */
    private fun volumePrefix(text: String, from: Int, to: Int): Int? {
        var index = from + 1
        while (index < to && isTitleIndent(text[index])) index++
        if (index < to && text[index] == '之') {
            index++
            while (index < to && isTitleIndent(text[index])) index++
        }
        var numerals = 0
        var numeralEnd = index
        while (index < to) {
            val ch = text[index]
            if (isTitleIndent(ch)) {
                index++
                continue
            }
            if (numerals < MAX_NUMERALS && NUMERALS.indexOf(ch) >= 0) {
                index++
                numerals++
                numeralEnd = index
                continue
            }
            break
        }
        return if (numerals == 0) null else numeralEnd
    }

    private fun fixedPrefix(text: String, from: Int, to: Int): Int? {
        for (word in FIXED) {
            if (to - from >= word.length && text.regionMatches(from, word, 0, word.length)) {
                return from + word.length
            }
        }
        return null
    }

    private fun englishFixedPrefix(text: String, from: Int, to: Int): Int {
        for (word in ENGLISH_FIXED) {
            if (regionMatchesIgnoringCase(text, from, to, word)) {
                val end = from + word.length
                if (end >= to || !isAsciiLetter(text[end])) return end
            }
        }
        return -1
    }

    private fun englishNumberedPrefix(text: String, from: Int, to: Int): Int? {
        for (word in ENGLISH_NUMBERED) {
            if (!regionMatchesIgnoringCase(text, from, to, word)) continue
            var index = from + word.length
            if (index < to && isAsciiLetter(text[index])) continue
            while (index < to && isTitleIndent(text[index])) index++
            val end = readEnglishNumber(text, index, to)
            if (end > index) return end
        }
        return null
    }

    private fun readEnglishNumber(text: String, from: Int, to: Int): Int {
        var index = from
        var digits = 0
        while (index < to && digits < 6 && isAsciiOrFullwidthDigit(text[index])) {
            index++
            digits++
        }
        if (digits > 0) return index
        var roman = 0
        while (index < to && roman < 8 && text[index] in "IVXLCDM") {
            index++
            roman++
        }
        return if (roman > 0) index else from
    }

    private fun regionMatchesIgnoringCase(text: String, from: Int, to: Int, word: String): Boolean =
        to - from >= word.length && text.regionMatches(from, word, 0, word.length, ignoreCase = true)

    private fun isAsciiLetter(ch: Char): Boolean = ch in 'A'..'Z' || ch in 'a'..'z'

    private fun isAsciiOrFullwidthDigit(ch: Char): Boolean = ch in '0'..'9' || ch in '０'..'９'

    private fun plausibleTail(
        text: String,
        prefixEnd: Int,
        to: Int,
        unit: Char,
        indented: Boolean,
    ): Boolean {
        if (prefixEnd >= to) return true
        // 标点标题主要出现在章/回/话；缩进的“第一节……”更可能是课堂节次。
        if (indented && unit != NO_UNIT && STRONG_PUNCTUATION_UNITS.indexOf(unit) < 0 &&
            hasTitlePunctuation(text, prefixEnd, to)
        ) {
            return false
        }

        val tailLength = to - prefixEnd
        if (!isSeparator(text[prefixEnd])) {
            if (tailLength > MAX_CONCATENATED_TAIL) return false
            // “第一节课”“第一回合”“第一章节”里的后续字通常不是标题。
            if (unit == '节' && text[prefixEnd] == '课') return false
            if (unit == '回' && text[prefixEnd] == '合') return false
            if (unit == '章' && (text[prefixEnd] == '节' || text[prefixEnd] == '程')) return false
            for (word in NARRATIVE_STARTS) {
                if (regionMatches(text, prefixEnd, to, word)) return false
            }
        }
        return true
    }

    private fun hasTitlePunctuation(text: String, from: Int, to: Int): Boolean {
        for (index in from until to) {
            if (TITLE_PUNCTUATION.indexOf(text[index]) >= 0) return true
        }
        return false
    }

    private fun regionMatches(text: String, from: Int, to: Int, word: String): Boolean =
        to - from >= word.length && text.regionMatches(from, word, 0, word.length)

    private fun isSeparator(ch: Char): Boolean = when (ch) {
        ' ', '\t', '\u3000', '\u00A0', ':', '：', '-', '—', '–', '·', '、', '.', '．',
        '（', '(', '[', '【', '「', '『', '《', '〈',
        '）', ')', ']', '】', '」', '』', '》', '〉' -> true
        else -> false
    }

    /** 供测试和诊断：标题是否以 Chapter（不区分大小写）开头。 */
    fun isEnglishChapter(line: String): Boolean =
        line.trimStart { isTitleIndent(it) }.lowercase(Locale.ROOT).startsWith("chapter")
}
