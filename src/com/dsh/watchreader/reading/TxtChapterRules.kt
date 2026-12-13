package com.dsh.watchreader.reading

import java.util.Locale

/**
 * TXT 章节标题规则。
 *
 * 只做“按行候选 + 首字快速过滤 + 手动扫描”，不对全文跑多行正则：
 * - 候选项先看缩进后的首字，绝大多数正文行在 O(1) 后返回；
 * - 数字只用 ASCII/中文数字，避免 `\\d` 的 Unicode 差异；
 * - 标题长度、句末标点和叙述性后续文本用于压制“第一章讲述了……”这类正文。
 *
 * 支持的标题：第N章/节/回/卷/集/部/篇、序章、楔子、引子、前言、后记、尾声、
 * 番外、终章、Chapter N。卷和章在同一行（第一卷 第一章）按一行标题处理。
 */
internal object TxtChapterRules {
    const val MAX_TITLE_CHARS = 40
    private const val MAX_TITLE_TAIL = 30
    private const val MAX_CONCATENATED_TAIL = 20

    private const val NUMERALS = "0123456789零〇一二三四五六七八九十百千万两"
    private const val UNITS = "章节回卷集部篇"

    /** 固定标题词，按长度从长到短匹配，避免“前言”被“前”截断。 */
    private val FIXED = arrayOf("序章", "楔子", "引子", "前言", "后记", "尾声", "番外", "终章")

    /** 没有分隔符时，正文更常见的开头；真实标题很少这样写。 */
    private val NARRATIVE_STARTS = arrayOf(
        "讲述", "写道", "写到", "说的", "说明", "描写", "介绍", "主要", "内容", "剧情", "故事",
        "中", "里", "内", "的", "了", "是", "在", "从", "到", "把", "被", "将", "让", "使", "为",
        "有", "说", "讲", "课",
    )

    /** 返回去掉首尾缩进后的标题；不是标题返回 null。 */
    fun match(text: String, lineStart: Int, lineEnd: Int): String? {
        var from = lineStart
        while (from < lineEnd && isIndent(text[from])) from++
        var to = lineEnd
        while (to > from && text[to - 1] <= ' ') to--
        val length = to - from
        if (length < 2 || length > MAX_TITLE_CHARS) return null

        val prefixEnd = when (text[from]) {
            '第' -> numberedPrefix(text, from, to)
            '序', '楔', '引', '前', '后', '尾', '番', '终' -> fixedPrefix(text, from, to)
            'C', 'c' -> chapterPrefix(text, from, to)
            else -> -1
        }
        if (prefixEnd < 0) return null
        if (!plausibleTail(text, from, prefixEnd, to)) return null
        return text.substring(from, to)
    }

    private fun numberedPrefix(text: String, from: Int, to: Int): Int {
        var index = from + 1
        var numerals = 0
        while (index < to && numerals < 10 && NUMERALS.indexOf(text[index]) >= 0) {
            index++
            numerals++
        }
        if (numerals == 0 || index >= to) return -1
        return if (UNITS.indexOf(text[index]) >= 0) index + 1 else -1
    }

    private fun fixedPrefix(text: String, from: Int, to: Int): Int {
        for (word in FIXED) {
            if (to - from >= word.length && text.regionMatches(from, word, 0, word.length)) {
                return from + word.length
            }
        }
        return -1
    }

    private fun chapterPrefix(text: String, from: Int, to: Int): Int {
        val word = "chapter"
        if (to - from < word.length || !text.regionMatches(from, word, 0, word.length, ignoreCase = true)) {
            return -1
        }
        var index = from + word.length
        while (index < to && (text[index] == ' ' || text[index] == '\u3000' || text[index] == '\t')) index++
        val digitsStart = index
        while (index < to && index - digitsStart < 4 && text[index] in '0'..'9') index++
        if (index == digitsStart) return -1
        return index
    }

    private fun plausibleTail(text: String, titleStart: Int, prefixEnd: Int, to: Int): Boolean {
        val tailLength = to - prefixEnd
        if (tailLength == 0) return true
        if (tailLength > MAX_TITLE_TAIL) return false
        // 标题几乎不会带句末/句中标点；带这些字符的多半是正文句子。
        for (index in prefixEnd until to) {
            when (text[index]) {
                '。', '！', '？', '；', '，', '、', '…', '.', '!', '?', ';', ',' -> return false
            }
        }
        val first = text[prefixEnd]
        if (isSeparator(first)) return true
        // 没有空格/冒号分隔时，只接受很短的标题尾巴，并排除叙述性开头。
        if (tailLength > MAX_CONCATENATED_TAIL) return false
        val tail = text.substring(prefixEnd, to)
        for (word in NARRATIVE_STARTS) {
            if (tail.startsWith(word)) return false
        }
        // “第一节课/第一章节”里的“课”“节”通常不是标题。
        if (text[titleStart] == '第' && (tail.startsWith("课") || tail.startsWith("节"))) return false
        return true
    }

    private fun isIndent(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '\u3000'

    private fun isSeparator(ch: Char): Boolean = when (ch) {
        ' ', '\t', '\u3000', ':', '：', '-', '—', '–', '·', '、', '.', '）', ')', ']', '】' -> true
        else -> false
    }

    /** 供测试和诊断：标题是否以 Chapter（不区分大小写）开头。 */
    fun isEnglishChapter(line: String): Boolean =
        line.trimStart { isIndent(it) }.lowercase(Locale.ROOT).startsWith("chapter")
}
