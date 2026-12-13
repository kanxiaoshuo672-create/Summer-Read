package com.dsh.watchreader.data

import java.util.Locale

/**
 * 从文件名推导“系列名”，供阅读统计把同一本轻小说的多个分卷自动合在一起。
 *
 * 只做保守的尾缀剥离：
 * - 结尾的卷号：`第3卷`、`Vol.3`、`v03`、` 03`、`03`、`上` / `下`；
 * - 结尾的发布标签括号：`(epub)`、`【精校】`、`（作者：xx）`、`(1)`。
 *
 * 括号里的篇名（如「（进击篇）」）不是标签，会原样保留，避免把外传并进正传。
 * 清理后的名字一定非空；没有可剥离内容时返回文件名本身。
 */
internal object SeriesTitle {
    data class Candidate(val title: String, val stripped: Boolean)

    fun of(fileName: String): Candidate {
        val base = baseTitle(fileName)
        val cleaned = clean(base)
        val title = cleaned.ifEmpty { base }
        return Candidate(title, title != base)
    }

    fun key(fileName: String): String = of(fileName).title.lowercase(Locale.ROOT)

    /**
     * 识别导入器生成的重复副本名：`书名-1.epub`（保留两份时 publishUnique 的后缀）。
     *
     * 这类 `-1`/`-2` 不带前导零，和卷号 `-01` 区分；统计页据此避免把同一本书的
     * 重复副本算成两个分卷。
     */
    fun duplicateBase(fileName: String): String? {
        val base = baseTitle(fileName)
        val hyphen = DUPLICATE_SUFFIX.find(base)
        if (hyphen != null) {
            if (hyphen.groupValues[1].startsWith("0")) return null
            return base.substring(0, hyphen.range.first).trim().ifEmpty { null }
        }
        val paren = DUPLICATE_PAREN.find(base) ?: return null
        return base.substring(0, paren.range.first).trim().ifEmpty { null }
    }

    fun baseTitle(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        val noExt = if (dot > 0) fileName.substring(0, dot) else fileName
        return noExt.trim()
    }

    private const val CN_NUMBER = "0-9零〇一二三四五六七八九十百千两"

    private val BRACKET = Regex("[【\\[（(][^】\\]）)]*[】\\]）)]")
    private val VOLUME_WORD = Regex(
        "(?i)(?:第\\s*[$CN_NUMBER]{1,4}\\s*[卷册部集话話章回]|(?:volume|vol\\.?|book)\\s*[0-9]{1,3}|[vV]\\s*[0-9]{1,3})\\s*$",
    )
    private val SEPARATOR_NUMBER = Regex(
        "[\\s_\\-—–·・.]+(?:[0-9]{1,3}|[IVXLCDM]{1,8}|" +
            "[一二三四五六七八九十]{1,4}|上|中|下|前篇|后篇|後篇|前编|前編|后编|後編|续篇|續篇|完结|完結)\\s*$",
        RegexOption.IGNORE_CASE,
    )
    /** 没有分隔符的卷号只认「01」这类带前导零的写法，避免误伤 `1Q84`。 */
    private val ZERO_NUMBER = Regex("0[0-9]{1,3}\\s*$")
    /** 「（进击篇）1」这类括号后紧跟的卷号；括号里的篇名保留。 */
    private val BRACKET_NUMBER = Regex("[）)\\]】]\\s*[0-9]{1,3}\\s*$")

    /**
     * 中文/日文标题后直接跟卷号（`反文字的数秘术师5`、`五分钟！1`）。
     *
     * 只认中日文字符或句末标点后面的数字：`1Q84`、`1984` 这类以数字结尾的
     * 真书名不会被拆。
     */
    private val CJK_NUMBER = Regex("[\u3040-\u30FF\u3400-\u9FFF\uF900-\uFAFF！？」』】]\\s*[0-9]{1,3}\\s*$")

    /** 文件名尾部的作者标注：`_作者：りんごかげき`、` 作者：アサウラ`。 */
    private val AUTHOR_SUFFIX = Regex("(?i)[\\s_\\-—–·・]+(?:作者|著者|by)\\s*[:：]\\s*.*$")
    private val DUPLICATE_SUFFIX = Regex("-(\\d{1,2})$")
    /** 系统/网盘常见的「书名 (1)」副本后缀；只在原书也存在时才算重复副本。 */
    private val DUPLICATE_PAREN = Regex("\\s*[（(]\\d{1,2}[）)]$")
    private val SEPARATOR_TAIL = Regex("[\\s_\\-—–·・.]+$")

    private val TAGS = setOf(
        "epub", "txt", "mobi", "azw3", "pdf", "全本", "完结", "完結", "连载", "連載",
        "精校", "校对", "校對", "精排", "排版", "整理", "重制", "自制", "插图", "插畫",
        "插图版", "插畫版", "简中", "繁中", "简体", "繁体", "中文", "汉化", "无删减",
        "未删减", "完", "全", "番外", "番外篇", "新版", "旧版",
    )

    private fun clean(base: String): String {
        var s = fullWidthDigits(base)
        s = BRACKET.replace(s) { match ->
            if (isTag(match.value.substring(1, match.value.length - 1))) " " else match.value
        }
        s = AUTHOR_SUFFIX.replace(s, "")
        s = trimTail(s)
        var changed = true
        while (changed && s.isNotEmpty()) {
            changed = false
            val bracketNumber = BRACKET_NUMBER.find(s)
            if (bracketNumber != null && bracketNumber.range.last == s.lastIndex) {
                s = trimTail(s.substring(0, bracketNumber.range.first + 1))
                changed = true
                continue
            }
            for (pattern in listOf(VOLUME_WORD, SEPARATOR_NUMBER, ZERO_NUMBER)) {
                val match = pattern.find(s)
                if (match != null && match.range.last == s.lastIndex) {
                    s = trimTail(s.substring(0, match.range.first))
                    changed = true
                    break
                }
            }
            if (changed) continue
            val cjkNumber = CJK_NUMBER.find(s)
            if (cjkNumber != null && cjkNumber.range.last == s.lastIndex) {
                val digits = cjkNumber.value.indexOfFirst { it in '0'..'9' }
                s = s.substring(0, cjkNumber.range.first + digits)
                changed = true
            }
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /** 括号内容是否只是发布标签/卷号，而不是篇名。 */
    private fun isTag(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return true
        if (text.all(Char::isDigit) && text.length <= 4) return true
        if (text.length <= 4 && VOLUME_WORD.matches(text)) return true
        if (text.length <= 2 && text.all { it in "上中下卷册部集" }) return true
        if (text in setOf("前篇", "后篇", "後篇", "前编", "前編", "后编", "後編", "续", "續", "结束", "終")) {
            return true
        }
        val lower = text.lowercase(Locale.ROOT)
        if (lower in TAGS) return true
        if (lower.startsWith("by ") || lower.startsWith("作者") || lower.startsWith("著")) return true
        return text.endsWith("著")
    }

    private fun trimTail(value: String): String =
        SEPARATOR_TAIL.replace(value.trim(), "").trim()

    private fun fullWidthDigits(value: String): String {
        val out = StringBuilder(value.length)
        for (ch in value) {
            out.append(
                when (ch) {
                    in '０'..'９' -> '0' + (ch - '０')
                    '　' -> ' '
                    else -> ch
                },
            )
        }
        return out.toString()
    }
}
