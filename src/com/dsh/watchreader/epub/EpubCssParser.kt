package com.dsh.watchreader.epub

import java.util.Locale
import java.util.regex.Pattern

/**
 * 已编译的复合选择器片段：tag 为空表示通配，id 为空表示不限定。
 *
 * 预编译后匹配一个元素只需要字符串比较，不必每次从选择器原文 substring。
 */
internal class SelectorPart(val tag: String, val id: String?, val classes: List<String>)

/** One CSS declaration, normalized to lower-case property and value. */
internal class CssDeclaration(val property: String, val value: String, val important: Boolean) {
    /** 属性在 ComputedStyle 定长数组里的槽位；未知属性为 -1，级联时直接跳过。 */
    val slot: Int = ComputedStyle.indexOf(property)
}

/** A parsed rule: compound selector parts, computed specificity and declarations. */
internal class CssRule(
    val selector: Array<String>,
    val specificity: Int,
    val declarations: List<CssDeclaration>,
    /** 与 [selector] 一一对应的已编译片段，匹配时只比较字符串。 */
    val parts: Array<SelectorPart>,
)

/**
 * EPUB CSS text parsing and value validation.
 * Kept free of the HTML tree so the parsing rules are testable on the host JVM.
 */
internal object EpubCssParser {
    val PROPERTIES = arrayOf(
        "font-weight", "font-style", "text-align", "text-indent",
        "margin-left", "margin-right", "margin-top", "margin-bottom",
        "font-size", "line-height", "text-decoration", "display",
    )

    private val SPACE = Pattern.compile("\\s+")
    private val SELECTOR = Pattern.compile("(?:[a-zA-Z_][a-zA-Z0-9_-]*|\\*)?(?:[.#][a-zA-Z0-9_-]+)*")
    private val IMPORTANT = Pattern.compile("![\\s]*important[\\s]*$")
    private val WEIGHT = Pattern.compile("normal|bold|bolder|lighter|[1-9]00")
    private val FONT_STYLE = Pattern.compile("normal|italic|oblique")
    private val ALIGN = Pattern.compile("left|right|center|justify|start|end")
    private val LENGTH = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:em|rem|px|pt|%)")
    private val NUMBER = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")
    private val ZERO = Pattern.compile("[+-]?0(?:\\.0*)?")
    private val FONT_SIZE_KEYWORD = Pattern.compile("xx-small|x-small|small|medium|large|x-large|xx-large|smaller|larger")
    private val TEXT_DECORATION = Pattern.compile(
        "(?:none|underline|overline|line-through|blink)(?:\\s+(?:underline|overline|line-through|blink))*",
    )
    private val DISPLAY = Pattern.compile(
        "none|block|inline|inline-block|list-item|table|table-row|table-cell|table-caption|flex|grid",
    )

    fun parse(
        source: String,
        rules: MutableList<CssRule>,
        checkCancelled: () -> Unit = {},
        maxRules: Int = Int.MAX_VALUE,
    ) {
        val css = stripComments(source)
        var pos = 0
        while (pos < css.length && rules.size < maxRules) {
            checkCancelled()
            while (pos < css.length && (Character.isWhitespace(css[pos]) || css[pos] == '\ufeff')) pos++
            val open = css.indexOf('{', pos)
            if (open < 0) break
            val semicolon = css.indexOf(';', pos)
            if (css[pos] == '@' && semicolon in pos until open) {
                pos = semicolon + 1
                continue
            }
            var depth = 1
            var end = open + 1
            while (end < css.length && depth > 0) {
                when (css[end++]) {
                    '{' -> depth++
                    '}' -> depth--
                }
            }
            if (depth != 0) break
            val selectors = css.substring(pos, open).trimAscii()
            if (!selectors.startsWith('@')) {
                val declarations = declarations(css.substring(open + 1, end - 1))
                for (selector in selectors.split(',')) {
                    if (rules.size >= maxRules) break
                    val rule = parseSelector(selector.trimAscii(), declarations)
                    if (rule != null) rules.add(rule)
                }
            }
            pos = end
        }
    }

    /**
     * 线性删除 CSS 注释。
     *
     * 旧实现用惰性正则匹配注释，在大量未闭合注释起始符上会退化成正则回溯，
     * 单个 512 KiB 样式表就能让解析线程卡住数分钟。这里按顺序找下一个开/闭标记，
     * 未闭合的注释保持原样（与旧正则不匹配时一致），最坏情况下也只扫描一遍字符串。
     */
    private fun stripComments(source: String): String {
        val firstOpen = source.indexOf("/*")
        if (firstOpen < 0) return source
        val output = StringBuilder(source.length)
        var position = 0
        var open = firstOpen
        while (open >= 0) {
            output.append(source, position, open)
            val close = source.indexOf("*/", open + 2)
            if (close < 0) {
                output.append(source, open, source.length)
                return output.toString()
            }
            position = close + 2
            open = source.indexOf("/*", position)
        }
        output.append(source, position, source.length)
        return output.toString()
    }

    fun parseSelector(value: String, declarations: List<CssDeclaration>): CssRule? {
        if (value.isEmpty()) return null
        val parts = SPACE.split(value)
        var specificity = 0
        val compiled = ArrayList<SelectorPart>(parts.size)
        for (part in parts) {
            if (part.isEmpty() || !SELECTOR.matcher(part).matches()) return null
            for (char in part) {
                when (char) {
                    '#' -> specificity += 10000
                    '.' -> specificity += 100
                }
            }
            when (part[0]) {
                '.', '#', '*' -> Unit
                else -> specificity++
            }
            compiled.add(compilePart(part))
        }
        return CssRule(parts, specificity, declarations, compiled.toTypedArray())
    }

    /** 拆出 tag/id/class 并只保留匹配需要的形态；调用前选择器已通过 SELECTOR 校验。 */
    private fun compilePart(part: String): SelectorPart {
        var pos = 0
        while (pos < part.length && part[pos] != '.' && part[pos] != '#') pos++
        val head = part.substring(0, pos)
        val tag = if (head.isEmpty() || head == "*") "" else head.lowercase(Locale.US)
        var id: String? = null
        val classes = ArrayList<String>(1)
        while (pos < part.length) {
            val kind = part[pos++]
            val start = pos
            while (pos < part.length && part[pos] != '.' && part[pos] != '#') pos++
            val name = part.substring(start, pos)
            if (kind == '#') id = name else classes.add(name)
        }
        return SelectorPart(tag, id, classes)
    }

    fun declarations(source: String): List<CssDeclaration> {
        if (source.isEmpty()) return emptyList()
        val result = mutableListOf<CssDeclaration>()
        val text = stripComments(source)
        for (entry in text.split(';')) {
            val colon = entry.indexOf(':')
            if (colon < 0) continue
            val property = entry.substring(0, colon).trimAscii().lowercase(Locale.US)
            var value = entry.substring(colon + 1).trimAscii().lowercase(Locale.US)
            val importantSuffix = IMPORTANT.matcher(value)
            val important = importantSuffix.find()
            if (important) value = value.substring(0, importantSuffix.start()).trimAscii()
            if (property == "margin") {
                val parts = SPACE.split(value)
                if (parts.size !in 1..4 || parts.any { !validValue("margin-top", it) }) continue
                val top = parts[0]
                val right = parts.getOrElse(1) { top }
                val bottom = parts.getOrElse(2) { top }
                val left = parts.getOrElse(3) { right }
                result.add(CssDeclaration("margin-top", top, important))
                result.add(CssDeclaration("margin-right", right, important))
                result.add(CssDeclaration("margin-bottom", bottom, important))
                result.add(CssDeclaration("margin-left", left, important))
            } else if (property in PROPERTIES && validValue(property, value)) {
                result.add(CssDeclaration(property, value, important))
            }
        }
        return result
    }

    fun validValue(property: String, value: String): Boolean {
        if (value == "inherit" || value == "initial" || value == "unset") return true
        return when (property) {
            "font-weight" -> WEIGHT.matcher(value).matches()
            "font-style" -> FONT_STYLE.matcher(value).matches()
            "text-align" -> ALIGN.matcher(value).matches()
            "font-size" -> FONT_SIZE_KEYWORD.matcher(value).matches() ||
                LENGTH.matcher(value).matches() || ZERO.matcher(value).matches()
            "line-height" -> value == "normal" || NUMBER.matcher(value).matches() ||
                LENGTH.matcher(value).matches() || ZERO.matcher(value).matches()
            "text-decoration" -> TEXT_DECORATION.matcher(value).matches()
            "display" -> DISPLAY.matcher(value).matches()
            else -> LENGTH.matcher(value).matches() || ZERO.matcher(value).matches()
        }
    }

    // Exactly Java's default \s token boundaries, without allocating a split array per match.
    private fun cssWhitespace(char: Char): Boolean = when (char) {
        ' ', '\t', '\n', '\r', '\u000c', '\u000b' -> true
        else -> false
    }

    fun hasWord(words: String, value: String): Boolean {
        if (value.isEmpty()) return words.isEmpty()
        var pos = words.indexOf(value)
        while (pos >= 0) {
            val end = pos + value.length
            if ((pos == 0 || cssWhitespace(words[pos - 1])) &&
                (end == words.length || cssWhitespace(words[end]))
            ) return true
            pos = words.indexOf(value, end)
        }
        return false
    }
}

// Match Java String.trim() so Unicode spacing still contributes to text offsets.
internal fun String.trimAscii(): String = trim { it <= ' ' }
