package com.dsh.watchreader.epub

import java.util.Locale
import java.util.regex.Pattern

/** One CSS declaration, normalized to lower-case property and value. */
internal class CssDeclaration(val property: String, val value: String, val important: Boolean)

/** A parsed rule: compound selector parts, computed specificity and declarations. */
internal class CssRule(
    val selector: Array<String>,
    val specificity: Int,
    val declarations: List<CssDeclaration>,
)

/**
 * EPUB CSS text parsing and value validation.
 * Kept free of the HTML tree so the parsing rules are testable on the host JVM.
 */
internal object EpubCssParser {
    val PROPERTIES = arrayOf(
        "font-weight", "font-style", "text-align", "text-indent",
        "margin-left", "margin-right", "margin-top", "margin-bottom",
    )

    private val COMMENT = Pattern.compile("(?s)/\\*.*?\\*/")
    private val SPACE = Pattern.compile("\\s+")
    private val SELECTOR = Pattern.compile("(?:[a-zA-Z_][a-zA-Z0-9_-]*|\\*)?(?:[.#][a-zA-Z0-9_-]+)*")
    private val IMPORTANT = Pattern.compile("![\\s]*important[\\s]*$")
    private val WEIGHT = Pattern.compile("normal|bold|bolder|lighter|[1-9]00")
    private val FONT_STYLE = Pattern.compile("normal|italic|oblique")
    private val ALIGN = Pattern.compile("left|right|center|justify|start|end")
    private val LENGTH = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:em|rem|px|pt|%)")
    private val ZERO = Pattern.compile("[+-]?0(?:\\.0*)?")

    fun parse(source: String, rules: MutableList<CssRule>, checkCancelled: () -> Unit = {}) {
        val css = COMMENT.matcher(source).replaceAll("")
        var pos = 0
        while (pos < css.length) {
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
                    val rule = parseSelector(selector.trimAscii(), declarations)
                    if (rule != null) rules.add(rule)
                }
            }
            pos = end
        }
    }

    fun parseSelector(value: String, declarations: List<CssDeclaration>): CssRule? {
        if (value.isEmpty()) return null
        val parts = SPACE.split(value)
        var specificity = 0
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
        }
        return CssRule(parts, specificity, declarations)
    }

    fun declarations(source: String): List<CssDeclaration> {
        if (source.isEmpty()) return emptyList()
        val result = mutableListOf<CssDeclaration>()
        val text = COMMENT.matcher(source).replaceAll("")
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
