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
        "font-family", "vertical-align", "padding-left", "padding-right",
        "padding-top", "padding-bottom", "letter-spacing", "word-spacing",
        "white-space",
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
    private val VERTICAL_ALIGN = Pattern.compile("baseline|sub|super|top|text-top|middle|bottom|text-bottom")
    private val WHITE_SPACE = Pattern.compile("normal|nowrap|pre|pre-wrap|pre-line|break-spaces")
    private val PADDING_LENGTH =
        Pattern.compile("\\+?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:em|rem|px|pt|%)?")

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
            if (property == "margin" || property == "padding") {
                val prefix = if (property == "padding") "padding" else "margin"
                if (value == "inherit" || value == "initial" || value == "unset") {
                    result.add(CssDeclaration("$prefix-top", value, important))
                    result.add(CssDeclaration("$prefix-right", value, important))
                    result.add(CssDeclaration("$prefix-bottom", value, important))
                    result.add(CssDeclaration("$prefix-left", value, important))
                    continue
                }
                val parts = SPACE.split(value)
                if (parts.size !in 1..4 || parts.any { !validValue("$prefix-top", it) }) continue
                val top = parts[0]
                val right = parts.getOrElse(1) { top }
                val bottom = parts.getOrElse(2) { top }
                val left = parts.getOrElse(3) { right }
                result.add(CssDeclaration("$prefix-top", top, important))
                result.add(CssDeclaration("$prefix-right", right, important))
                result.add(CssDeclaration("$prefix-bottom", bottom, important))
                result.add(CssDeclaration("$prefix-left", left, important))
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
            "font-family" -> validFontFamily(value)
            "vertical-align" -> VERTICAL_ALIGN.matcher(value).matches() ||
                LENGTH.matcher(value).matches() || ZERO.matcher(value).matches()
            "padding-left", "padding-right", "padding-top", "padding-bottom" ->
                PADDING_LENGTH.matcher(value).matches()
            "letter-spacing", "word-spacing" -> value == "normal" ||
                LENGTH.matcher(value).matches() || ZERO.matcher(value).matches()
            "white-space" -> WHITE_SPACE.matcher(value).matches()
            else -> LENGTH.matcher(value).matches() || ZERO.matcher(value).matches()
        }
    }

    /**
     * CSS family lists may contain quoted names, spaces and CJK characters. We keep
     * the list as a normalized lookup key and only reject control/syntax characters;
     * quoting and commas are preserved so later fallback selection remains possible.
     */
    private fun validFontFamily(value: String): Boolean {
        if (value.isEmpty() || value.length > 512) return false
        var quote = '\u0000'
        var itemStart = 0
        fun itemText(end: Int): String? {
            val item = value.substring(itemStart, end).trimAscii()
            if (item.isEmpty()) return null
            val unquoted = if (item.length >= 2 &&
                ((item.first() == '\'' && item.last() == '\'') || (item.first() == '"' && item.last() == '"'))
            ) {
                item.substring(1, item.length - 1).trimAscii()
            } else {
                item
            }
            return unquoted.takeIf { it.isNotEmpty() }
        }
        for (index in value.indices) {
            val ch = value[index]
            when {
                quote != '\u0000' -> if (ch == quote) quote = '\u0000' else if (ch == '\n' || ch == '\r') return false
                ch == '\'' || ch == '"' -> quote = ch
                ch == ',' -> {
                    if (itemText(index) == null) return false
                    itemStart = index + 1
                }
                ch == ';' || ch == '{' || ch == '}' || ch == '<' || ch == '>' || ch == '\u0000' -> return false
            }
        }
        return quote == '\u0000' && itemText(value.length) != null
    }

    /**
     * Extracts @font-face rules without changing the main rule-list parser. A broken
     * face is skipped locally; it must never discard the rest of the stylesheet.
     */
    fun fontFaces(source: String, baseDir: String): List<EpubFontFace> {
        val css = stripComments(source)
        val result = ArrayList<EpubFontFace>(2)
        var search = 0
        while (true) {
            val at = css.indexOf("@font-face", search, ignoreCase = true)
            if (at < 0) break
            val before = if (at == 0) '\u0000' else css[at - 1]
            if (before != '\u0000' && (before.isLetterOrDigit() || before == '-' || before == '_')) {
                search = at + 11
                continue
            }
            val open = css.indexOf('{', at + 11)
            if (open < 0) break
            var depth = 1
            var end = open + 1
            while (end < css.length && depth > 0) {
                when (css[end++]) {
                    '{' -> depth++
                    '}' -> depth--
                }
            }
            if (depth != 0) break
            val body = css.substring(open + 1, end - 1)
            var family = ""
            var sources: List<String> = emptyList()
            var weight = "400"
            var style = "normal"
            for (entry in body.split(';')) {
                val colon = entry.indexOf(':')
                if (colon < 0) continue
                val property = entry.substring(0, colon).trimAscii().lowercase(Locale.US)
                val value = entry.substring(colon + 1).trimAscii()
                val lower = value.lowercase(Locale.US)
                when (property) {
                    "font-family" -> family = normalizeFontFamily(lower)
                    "src" -> sources = fontSources(value, baseDir)
                    "font-weight" -> {
                        val numeric = lower.toIntOrNull()
                        if (WEIGHT.matcher(lower).matches() || (numeric != null && numeric in 100..900)) {
                            weight = lower
                        }
                    }
                    "font-style" -> if (FONT_STYLE.matcher(lower).matches()) style = lower
                }
            }
            if (family.isNotEmpty() && sources.isNotEmpty()) {
                result.add(EpubFontFace(family, sources, weight, style))
            }
            search = end
        }
        return result
    }

    private fun normalizeFontFamily(value: String): String {
        if (!validFontFamily(value)) return ""
        val first = value.split(',').firstOrNull()?.trimAscii() ?: return ""
        return if (first.length >= 2 &&
            ((first.first() == '\'' && first.last() == '\'') || (first.first() == '"' && first.last() == '"'))
        ) {
            first.substring(1, first.length - 1).trimAscii()
        } else {
            first
        }
    }

    /** Only archive-relative url() sources are accepted; network/data sources are ignored. */
    private fun fontSources(value: String, baseDir: String): List<String> {
        val sources = ArrayList<String>(2)
        var index = 0
        while (true) {
            val start = value.indexOf("url(", index, ignoreCase = true)
            if (start < 0) break
            val close = value.indexOf(')', start + 4)
            if (close < 0) break
            var raw = value.substring(start + 4, close).trimAscii()
            if (raw.length >= 2 &&
                ((raw.first() == '\'' && raw.last() == '\'') || (raw.first() == '"' && raw.last() == '"'))
            ) {
                raw = raw.substring(1, raw.length - 1).trimAscii()
            }
            if (raw.isNotEmpty() && !raw.startsWith("//") && ':' !in raw && '\u0000' !in raw) {
                val path = EpubPathResolver.resolve(baseDir, raw)
                if (path.isNotEmpty() && path !in sources) sources.add(path)
            }
            index = close + 1
        }
        return sources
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
