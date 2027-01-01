package com.dsh.watchreader.epub

import android.graphics.Typeface
import com.dsh.watchreader.Block
import com.dsh.watchreader.data.Limits
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

internal class EpubAttributes {
    var id = ""
    var classes = ""
    var style = ""
    var src = ""
    var href = ""
    var rel = ""
    var type = ""
    var epubType = ""
    var role = ""
    var start = "1"
    var colspan = "1"
    var rowspan = "1"

    fun read(parser: XmlPullParser) {
        id = ""
        classes = ""
        style = ""
        src = ""
        href = ""
        rel = ""
        type = ""
        epubType = ""
        role = ""
        start = "1"
        colspan = "1"
        rowspan = "1"
        for (index in 0 until parser.attributeCount) {
            val rawName = parser.getAttributeName(index)
            val name = EpubXml.local(rawName)
            val value = parser.getAttributeValue(index) ?: continue
            when {
                name.equals("id", true) -> id = value
                name.equals("class", true) -> classes = value
                name.equals("style", true) -> style = value
                name.equals("src", true) -> src = value
                name.equals("href", true) -> href = value
                name.equals("rel", true) -> rel = value
                name.equals("type", true) -> {
                    if (rawName.length > name.length && rawName.endsWith(name, ignoreCase = true)) {
                        epubType = value
                    } else {
                        type = value
                    }
                }
                name.equals("role", true) -> role = value
                name.equals("start", true) -> start = value
                name.equals("colspan", true) -> colspan = value
                name.equals("rowspan", true) -> rowspan = value
            }
        }
    }
}

// Admission limits bound source-byte equivalents and rule counts; larger sheets parse in full.
internal const val CSS_CACHE_MAX_ENTRIES = 8
internal const val CSS_CACHE_MAX_BYTES = 256 * 1024
internal const val CSS_CACHE_MAX_RULES = 2048
internal const val CSS_CACHE_MAX_SHEET_MAX_BYTES = 64 * 1024

internal val BLOCK_TAGS = hashSetOf(
    "body", "p", "div", "li", "blockquote", "section", "article", "header", "footer",
    "main", "aside", "nav", "ul", "ol", "dl", "dt", "dd", "pre", "figure", "figcaption",
    "table", "tr", "td", "th", "address",
)

internal val RootTarget: MatchTarget = object : MatchTarget {
    override val tag = ""
    override val elementId = ""
    override val classList = ""
    override val inlineStyle = ""
    override val parentTarget: MatchTarget? = null
}

internal fun isSkipped(tag: String): Boolean = when (tag) {
    "head", "style", "script", "title", "link", "meta" -> true
    else -> false
}

internal const val MAX_STACK_DEPTH = 256
internal const val MAX_CHAPTER_CHARS = Limits.MAX_CHAPTER_CHARS
internal const val MAX_CHAPTER_BLOCKS = Limits.MAX_CHAPTER_BLOCKS
internal const val MAX_INLINE_CSS_CHARS = 256 * 1024
internal const val MAX_CSS_RULES_PER_CHAPTER = 4096
internal const val MAX_CSS_SOURCE_BYTES = 512 * 1024
internal const val MAX_INLINE_SVG_CHARS = 256 * 1024
internal const val MAX_INLINE_SVG_TOTAL_CHARS = 512 * 1024
internal const val MAX_LINKS_PER_CHAPTER = 4096
internal const val MAX_FOOTNOTES_PER_CHAPTER = 256
internal const val MAX_SVG_NODES = 4096
internal val FOOTNOTE_ITEM_TAGS = hashSetOf("li", "p", "div", "aside", "dd")
internal val SVG_VECTOR_TAGS = hashSetOf(
    "path", "rect", "circle", "ellipse", "line", "polyline", "polygon",
)

internal fun blockTag(tag: String): Boolean = EpubStyleResolver.headingLevel(tag) > 0 || tag in BLOCK_TAGS

internal fun isBlockTag(tag: String): Boolean = blockTag(tag)

internal fun isFootnoteContainer(tag: String, attributes: EpubAttributes): Boolean {
    val type = (attributes.epubType + " " + attributes.type).lowercase(Locale.US)
    val role = attributes.role.lowercase(Locale.US)
    val classes = attributes.classes.lowercase(Locale.US)
    return EpubCssParser.hasWord(type, "footnotes") ||
        EpubCssParser.hasWord(type, "endnotes") ||
        EpubCssParser.hasWord(type, "rearnotes") ||
        EpubCssParser.hasWord(role, "doc-endnotes") ||
        EpubCssParser.hasWord(classes, "footnotes") ||
        EpubCssParser.hasWord(classes, "endnotes") ||
        EpubCssParser.hasWord(classes, "footnote-list") ||
        EpubCssParser.hasWord(classes, "endnote-list")
}

internal fun isFootnoteTarget(tag: String, attributes: EpubAttributes): Boolean {
    val type = (attributes.epubType + " " + attributes.type).lowercase(Locale.US)
    val role = attributes.role.lowercase(Locale.US)
    val classes = attributes.classes.lowercase(Locale.US)
    return EpubCssParser.hasWord(type, "footnote") ||
        EpubCssParser.hasWord(type, "endnote") ||
        EpubCssParser.hasWord(type, "rearnote") ||
        EpubCssParser.hasWord(type, "doc-footnote") ||
        EpubCssParser.hasWord(type, "doc-endnote") ||
        EpubCssParser.hasWord(role, "doc-footnote") ||
        EpubCssParser.hasWord(role, "doc-endnote") ||
        EpubCssParser.hasWord(classes, "footnote") ||
        EpubCssParser.hasWord(classes, "endnote") ||
        EpubCssParser.hasWord(classes, "footnote-item") ||
        EpubCssParser.hasWord(classes, "endnote-item")
}

internal fun isNoteref(attributes: EpubAttributes): Boolean {
    val type = (attributes.epubType + " " + attributes.type).lowercase(Locale.US)
    val role = attributes.role.lowercase(Locale.US)
    val classes = attributes.classes.lowercase(Locale.US)
    return EpubCssParser.hasWord(type, "noteref") ||
        EpubCssParser.hasWord(type, "doc-noteref") ||
        EpubCssParser.hasWord(role, "doc-noteref") ||
        EpubCssParser.hasWord(classes, "noteref") ||
        EpubCssParser.hasWord(classes, "footnote-ref") ||
        EpubCssParser.hasWord(classes, "endnote-ref") ||
        EpubCssParser.hasWord(classes, "footnoteref")
}

internal fun exactStyleOf(style: ComputedStyle): Int =
    (if (style.bold) Typeface.BOLD else Typeface.NORMAL) or
        (if (style.italic) Typeface.ITALIC else Typeface.NORMAL)

internal fun applyBlockStyle(block: Block, style: ComputedStyle) {
    block.alignment = style.textAlign
    block.center = block.alignment == "center"
    block.textIndent = style.textIndent
    block.marginLeft = style.marginLeft
    block.marginRight = style.marginRight
    block.marginTop = style.marginTop
    block.marginBottom = style.marginBottom
    block.fontSize = style.fontSize
    block.lineHeight = style.lineHeight
    block.underline = style.textDecoration?.contains("underline") == true
    block.fontFamily = style.fontFamily
    block.letterSpacing = style.letterSpacing
    block.wordSpacing = style.wordSpacing
    block.whiteSpace = style.whiteSpace
    block.paddingLeft = style.paddingLeft
    block.paddingRight = style.paddingRight
    block.paddingTop = style.paddingTop
    block.paddingBottom = style.paddingBottom
}

internal fun hasVisibleText(text: CharSequence): Boolean {
    for (index in text.indices) {
        if (!text[index].isWhitespace()) return true
    }
    return false
}

/** 与 `[\\t\\n\\r\\f ]+ → " "` 等价；没有需要折叠的空白时直接返回原串。 */
internal fun collapse(raw: String?): String {
    if (raw.isNullOrEmpty()) return ""
    var index = 0
    while (index < raw.length) {
        val ch = raw[index]
        if (isHtmlSpace(ch) && (ch != ' ' || (index > 0 && isHtmlSpace(raw[index - 1])))) break
        index++
    }
    if (index == raw.length) return raw
    val out = StringBuilder(raw.length)
    var pendingSpace = false
    for (ch in raw) {
        if (isHtmlSpace(ch)) {
            if (!pendingSpace) {
                out.append(' ')
                pendingSpace = true
            }
        } else {
            out.append(ch)
            pendingSpace = false
        }
    }
    return out.toString()
}

internal fun isHtmlSpace(ch: Char): Boolean =
    ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000c'
