package com.dsh.watchreader.epub

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.StyleSpan
import com.dsh.watchreader.Block
import com.dsh.watchreader.Chapter
import java.io.InputStream
import java.util.Locale
import java.util.regex.Pattern

/**
 * XHTML → Chapter 的内容转换：收集样式、执行级联、按块输出文本/标题/图片/分隔线。
 *
 * DOM 与 CSS 级联分别在 EpubDom / EpubStyleResolver；这里只保留 Android Spannable
 * 和块模型相关的代码，因此样式与结构可独立测试，内容转块行为保持原实现。
 */
internal class EpubContentParser(
    private val archive: EpubArchive,
    private val checkCancelled: () -> Unit,
) {
    private class CachedCss(val rules: List<CssRule>, val bytes: Int)

    private val cssCache = EpubCssCache<String, CachedCss>(
        CSS_CACHE_MAX_ENTRIES, CSS_CACHE_MAX_BYTES, CSS_CACHE_MAX_RULES, CSS_CACHE_SHEET_MAX_BYTES,
        CachedCss::bytes, { it.rules.size },
    )

    fun parse(input: InputStream, baseDir: String, chapter: Chapter) {
        val root = EpubDom.parse(input, checkCancelled)
        val rules = mutableListOf<CssRule>()
        collectCss(root, baseDir, rules)
        val output = TextBlocks(chapter)
        renderNode(root, emptyMap(), rules, output, null, 0, baseDir)
        output.flush()
    }

    fun clearCache() {
        cssCache.clear()
    }

    private fun externalCss(path: String): List<CssRule> {
        cssCache[path]?.let { return it.rules }
        val bytes = archive.read(path) ?: return emptyList()
        val rules = mutableListOf<CssRule>()
        EpubCssParser.parse(String(bytes, Charsets.UTF_8), rules, checkCancelled)
        val size = bytes.size
        // Cache admission is bounded and never truncates source or changes cascade order.
        cssCache.putIfCacheable(path, CachedCss(rules, size), size)
        return rules
    }

    private fun collectCss(node: EpubHtmlNode, baseDir: String, rules: MutableList<CssRule>) {
        checkCancelled()
        if (node.tag == "style") {
            val css = StringBuilder()
            for (child in node.children) if (child is String) css.append(child)
            EpubCssParser.parse(css.toString(), rules, checkCancelled)
        } else if (node.tag == "link" && EpubCssParser.hasWord(node.attr("rel").lowercase(Locale.US), "stylesheet")) {
            val href = node.attr("href")
            // EPUB assets only: never fetch network stylesheets.
            if (href.isNotEmpty() && ':' !in href && !href.startsWith("//")) {
                rules.addAll(externalCss(EpubPathResolver.resolve(baseDir, href)))
            }
        }
        for (child in node.children) {
            if (child is EpubHtmlNode) collectCss(child, baseDir, rules)
        }
    }

    /** StyleSpan normally ORs with the base font; an exact span also permits normal inside bold headings. */
    private class ComputedStyleSpan(private val exactStyle: Int) : StyleSpan(exactStyle) {
        private fun apply(paint: TextPaint) {
            paint.setTypeface(Typeface.create(paint.typeface, exactStyle))
            paint.setFakeBoldText(false)
            paint.setTextSkewX(0f)
        }

        override fun updateDrawState(paint: TextPaint) = apply(paint)

        override fun updateMeasureState(paint: TextPaint) = apply(paint)
    }

    private class TextBlocks(val chapter: Chapter) {
        val buffer = SpannableStringBuilder()
        private var blockStyle: Map<String, String?> = emptyMap()
        private var heading = 0

        fun append(text: String, style: Map<String, String?>, owner: Map<String, String?>?, level: Int) {
            if (text.isEmpty()) return
            if (buffer.isEmpty()) {
                blockStyle = owner ?: style
                heading = level
            }
            val start = buffer.length
            buffer.append(text) // CSS indentation never inserts characters into the searchable text.
            val weight = if (style.getValue("font-weight")!!.toInt() >= 600) Typeface.BOLD else Typeface.NORMAL
            val slant = if (style["font-style"] != "normal") Typeface.ITALIC else Typeface.NORMAL
            buffer.setSpan(ComputedStyleSpan(weight or slant), start, buffer.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        fun flush() {
            // 直接用字符扫描判断“这一块有没有正文”，避免为每个段落先 toString()
            // 复制一份完整字符串（大章节下是成百上千次无谓分配）。
            if (hasVisibleText(buffer)) {
                val copy = SpannableStringBuilder(buffer)
                val block = if (heading > 0) Block.heading(copy, heading) else Block.text(copy)
                applyBlockStyle(block, blockStyle)
                chapter.blocks.add(block)
                chapter.chars += copy.length
            }
            buffer.clear()
            buffer.clearSpans()
        }

        private fun hasVisibleText(text: CharSequence): Boolean {
            for (index in text.indices) {
                if (text[index] > ' ') return true
            }
            return false
        }
    }

    private fun renderNode(
        node: EpubHtmlNode,
        parent: Map<String, String?>,
        rules: List<CssRule>,
        output: TextBlocks,
        owner: Map<String, String?>?,
        heading: Int,
        baseDir: String,
    ) {
        checkCancelled()
        val tag = node.tag
        when (tag) {
            "head", "style", "script", "title", "link", "meta" -> return
        }
        val style = EpubStyleResolver.computed(node, parent, rules)
        val block = blockTag(tag)
        if (block) output.flush()
        val blockOwner = if (block) style else owner
        val blockHeading = if (block) EpubStyleResolver.headingLevel(tag) else heading
        when (tag) {
            "br" -> output.append("\n", style, blockOwner, blockHeading)
            "hr", "img", "image" -> {
                output.flush()
                if (tag == "hr") {
                    val line = Block.hr()
                    applyBlockStyle(line, style)
                    output.chapter.blocks.add(line)
                } else {
                    // <img src> 与 SVG 包装的 <image xlink:href> 都是正文插图；DOM 已去掉
                    // 命名空间前缀，xlink:href 在这里就是 href。片段引用 (#id) 不是图片。
                    val src = node.attr("src").ifEmpty { node.attr("href") }
                    if (src.isNotEmpty() && !src.startsWith("#") && ':' !in src && !src.startsWith("//")) {
                        val image = Block.image(EpubPathResolver.resolve(baseDir, src))
                        applyBlockStyle(image, style)
                        output.chapter.blocks.add(image)
                    }
                }
            }
            else -> for (child in node.children) {
                if (child is String) {
                    var text = HTML_SPACE.matcher(child).replaceAll(" ")
                    val last = output.buffer.lastOrNull()
                    if (text.startsWith(' ') && (last == null || last == ' ' || last == '\n')) {
                        text = text.substring(1)
                    }
                    output.append(text, style, blockOwner, blockHeading)
                } else {
                    renderNode(child as EpubHtmlNode, style, rules, output, blockOwner, blockHeading, baseDir)
                }
            }
        }
        if (block) output.flush()
    }

    private companion object {
        // Admission limits bound source-byte equivalents and rule counts; larger sheets parse in full.
        const val CSS_CACHE_MAX_ENTRIES = 8
        const val CSS_CACHE_MAX_BYTES = 256 * 1024
        const val CSS_CACHE_MAX_RULES = 2048
        const val CSS_CACHE_SHEET_MAX_BYTES = 64 * 1024
        val HTML_SPACE = Pattern.compile("[\\t\\n\\r\\f ]+")

        fun blockTag(tag: String): Boolean = EpubStyleResolver.headingLevel(tag) > 0 ||
            " body p div li blockquote section article header footer main aside nav "
                .plus("ul ol dl dt dd pre figure figcaption table tr td th address ").contains(" $tag ")

        fun applyBlockStyle(block: Block, style: Map<String, String?>) {
            block.alignment = style["text-align"]
            block.center = block.alignment == "center"
            block.textIndent = style["text-indent"]
            block.marginLeft = style["margin-left"]
            block.marginRight = style["margin-right"]
            block.marginTop = style["margin-top"]
            block.marginBottom = style["margin-bottom"]
        }
    }
}
