package com.dsh.watchreader.epub

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import com.dsh.watchreader.Block
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.diagnostics.AppLog
import java.io.InputStream
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

/**
 * Inline font-size ratio: the block keeps its owner size and only a real delta
 * between child and owner becomes a RelativeSizeSpan. Same clamp as layout.
 */
internal object EpubFontScale {
    fun relative(child: String?, owner: String?): Float {
        val childValue = value(child) ?: return 1f
        val ownerValue = value(owner) ?: value("1em") ?: return 1f
        // A relative size cannot be compared with an absolute size without the
        // layout's base text size; keep those combinations at 1 instead of guessing.
        if (childValue.unit != ownerValue.unit) return 1f
        val scale = childValue.value / ownerValue.value
        return if (scale.isFinite()) scale.coerceIn(.6f, 1.8f) else 1f
    }

    private enum class Unit { RELATIVE, PX }

    private class Value(val value: Float, val unit: Unit)

    private fun value(raw: String?): Value? {
        val text = raw?.trim { it <= ' ' }?.lowercase(Locale.US) ?: return null
        return when (text) {
            "xx-small" -> Value(.6f, Unit.RELATIVE)
            "x-small" -> Value(.7f, Unit.RELATIVE)
            "small" -> Value(.85f, Unit.RELATIVE)
            "medium", "initial", "inherit", "unset" -> Value(1f, Unit.RELATIVE)
            "large" -> Value(1.15f, Unit.RELATIVE)
            "x-large" -> Value(1.3f, Unit.RELATIVE)
            "xx-large" -> Value(1.5f, Unit.RELATIVE)
            "smaller" -> Value(.85f, Unit.RELATIVE)
            "larger" -> Value(1.2f, Unit.RELATIVE)
            else -> when {
                text.endsWith("rem") -> number(text.dropLast(3))?.let { Value(it, Unit.RELATIVE) }
                text.endsWith("em") -> number(text.dropLast(2))?.let { Value(it, Unit.RELATIVE) }
                text.endsWith("%") -> number(text.dropLast(1))?.let { Value(it / 100f, Unit.RELATIVE) }
                text.endsWith("px") -> number(text.dropLast(2))?.let { Value(it, Unit.PX) }
                text.endsWith("pt") -> number(text.dropLast(2))?.let { Value(it * 4f / 3f, Unit.PX) }
                else -> null
            }
        }
    }

    private fun number(text: String): Float? = try {
        text.toFloat()
    } catch (_: Exception) {
        null
    }
}

internal enum class InlineSpanKind { BOLD_ITALIC, UNDERLINE, RELATIVE_SIZE }

internal data class InlineSpanRange(
    val kind: InlineSpanKind,
    val start: Int,
    val end: Int,
    val style: Int = 0,
    val scale: Float = 1f,
)

/**
 * Decides span ranges for one paragraph without touching Android text classes.
 * Same-style adjacent text stays in one range; attributes evolve independently.
 */
internal class InlineStyleTracker(private val emit: (InlineSpanRange) -> Unit) {
    private var styleStart = 0
    private var spanStyle = -1
    private var underlineStart = -1
    private var scaleStart = -1
    private var spanScale = 1f

    fun reset() {
        styleStart = 0
        spanStyle = -1
        underlineStart = -1
        scaleStart = -1
        spanScale = 1f
    }

    fun append(offset: Int, exactStyle: Int, underlined: Boolean, fontScale: Float) {
        if (spanStyle == -1) {
            spanStyle = exactStyle
            styleStart = offset
        } else if (exactStyle != spanStyle) {
            closeStyle(offset)
            spanStyle = exactStyle
            styleStart = offset
        }
        if (underlined) {
            if (underlineStart < 0) underlineStart = offset
        } else if (underlineStart >= 0) {
            if (underlineStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.UNDERLINE, underlineStart, offset))
            }
            underlineStart = -1
        }
        if (fontScale != 1f) {
            if (scaleStart < 0) {
                scaleStart = offset
                spanScale = fontScale
            } else if (fontScale != spanScale) {
                if (scaleStart < offset) {
                    emit(InlineSpanRange(InlineSpanKind.RELATIVE_SIZE, scaleStart, offset, scale = spanScale))
                }
                scaleStart = offset
                spanScale = fontScale
            }
        } else if (scaleStart >= 0) {
            if (scaleStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.RELATIVE_SIZE, scaleStart, offset, scale = spanScale))
            }
            scaleStart = -1
            spanScale = 1f
        }
    }

    fun finish(offset: Int) {
        if (spanStyle != -1) closeStyle(offset)
        if (underlineStart >= 0 && underlineStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.UNDERLINE, underlineStart, offset))
        }
        if (scaleStart >= 0 && scaleStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.RELATIVE_SIZE, scaleStart, offset, scale = spanScale))
        }
        reset()
    }

    private fun closeStyle(end: Int) {
        if (styleStart < end) {
            emit(InlineSpanRange(InlineSpanKind.BOLD_ITALIC, styleStart, end, style = spanStyle))
        }
    }
}

/**
 * XHTML → Chapter 的内容转换：收集样式、执行级联、按块输出文本/标题/图片/分隔线。
 *
 * 生产路径是两遍流式解析：第一遍只收 `<style>`/`<link>`，第二遍边解析边渲染，
 * 不再构建整棵 DOM，因此峰值内存与文档大小无关（只与嵌套深度和单块大小有关）。
 * 级联与选择器匹配在 EpubStyleResolver，样式表缓存由 EpubCssCache 负责。
 */
internal class EpubContentParser(
    private val archive: EpubArchive,
    private val checkCancelled: () -> Unit,
) {
    private class CachedCss(val rules: List<CssRule>, val bytes: Int)

    private val cssCache = EpubCssCache<String, CachedCss>(
        CSS_CACHE_MAX_ENTRIES, CSS_CACHE_MAX_BYTES, CSS_CACHE_MAX_RULES, CSS_CACHE_MAX_SHEET_MAX_BYTES,
        CachedCss::bytes, { it.rules.size },
    )

    /**
     * @param open 本章 XHTML 的流工厂；两遍解析各打开一次，调用方负责保证返回新的流。
     */
    fun parse(open: () -> InputStream?, baseDir: String, chapter: Chapter) {
        val rules = mutableListOf<CssRule>()
        open()?.use { collectCss(it, baseDir, rules) }
        val cascade = Cascade(CssIndex(rules))
        val output = TextBlocks(chapter)
        open()?.use { render(it, cascade, output, baseDir) }
        output.flush()
        output.error?.let { chapter.error = it }
        if (output.overflow) chapter.error = "本章内容超过阅读器上限，已截断"
    }

    fun clearCache() {
        cssCache.clear()
    }

    private fun externalCss(path: String, maxRules: Int): List<CssRule> {
        if (maxRules <= 0) return emptyList()
        cssCache[path]?.let { cached ->
            // 缓存里的规则可能比本章剩余预算多；只取预算内的前缀，不改缓存内容。
            return if (cached.rules.size <= maxRules) cached.rules else cached.rules.subList(0, maxRules)
        }
        val bytes = try {
            archive.read(path, MAX_CSS_SOURCE_BYTES.toLong()) ?: return emptyList()
        } catch (error: Exception) {
            // 单个超大/损坏样式表不能让整章失败；正文仍按内联/默认样式渲染。
            AppLog.d("EpubContent", "css skipped ${AppLog.errorClass(error)}")
            return emptyList()
        }
        val rules = mutableListOf<CssRule>()
        EpubCssParser.parse(String(bytes, Charsets.UTF_8), rules, checkCancelled, MAX_CSS_RULES_PER_CHAPTER)
        val size = bytes.size
        // Cache admission is bounded and never truncates source or changes cascade order.
        cssCache.putIfCacheable(path, CachedCss(rules, size), size)
        return rules
    }

    /**
     * 第一遍：只关心样式表，正文一律跳过。
     *
     * 可见性放宽为 internal 仅用于 Host 测试样式预算；生产调用仍只有 [parse]。
     */
    internal fun collectCss(input: InputStream, baseDir: String, rules: MutableList<CssRule>) {
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        val attributes = Attributes()
        val sheet = StringBuilder()
        var inStyle = false
        var cssTruncated = false
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            checkCancelled()
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = EpubXml.lowerLocal(parser.name)
                    if (tag == "style") {
                        inStyle = true
                        sheet.setLength(0)
                    } else if (!inStyle && tag == "link") {
                        attributes.read(parser)
                        if (EpubCssParser.hasWord(attributes.rel.lowercase(Locale.US), "stylesheet")) {
                            val href = attributes.href
                            // EPUB assets only: never fetch network stylesheets.
                            if (href.isNotEmpty() && ':' !in href && !href.startsWith("//")) {
                                val remaining = (MAX_CSS_RULES_PER_CHAPTER - rules.size).coerceAtLeast(0)
                                if (remaining > 0) {
                                    val cssPath = EpubPathResolver.resolve(baseDir, href)
                                    val loaded = externalCss(cssPath, remaining)
                                    if (loaded.isNotEmpty()) {
                                        rules.addAll(loaded.take(remaining))
                                    }
                                }
                            }
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF ->
                    if (inStyle) {
                        val text = parser.text ?: ""
                        if (sheet.length + text.length <= MAX_INLINE_CSS_CHARS) {
                            sheet.append(text)
                        } else if (!cssTruncated) {
                            cssTruncated = true
                            AppLog.d("EpubContent", "inline css truncated")
                        }
                    }
                XmlPullParser.END_TAG -> if (inStyle && EpubXml.lowerLocal(parser.name) == "style") {
                    // EpubCssParser.parse(maxRules) is an absolute rule-list cap
                    // (checked against rules.size), so every <style> block shares the
                    // chapter budget instead of refilling it.
                    val ruleLimit = MAX_CSS_RULES_PER_CHAPTER
                    EpubCssParser.parse(
                        sheet.toString(), rules, checkCancelled,
                        ruleLimit,
                    )
                    inStyle = false
                }
            }
            event = parser.next()
        }
    }

    /** 第二遍：边解析边出块，祖先链只保留当前深度。 */
    private fun render(input: InputStream, cascade: Cascade, output: TextBlocks, baseDir: String) {
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        val stack = ArrayList<Frame>(24)
        val attributes = Attributes()
        var rootStyle: ComputedStyle? = null
        var suppressedDepth = 0
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            checkCancelled()
            if (output.overflow) break
            if (suppressedDepth > 0) {
                // 超过嵌套上限后不再为子树建 Frame，只数深度，避免恶意 XML 把栈撑爆。
                when (event) {
                    XmlPullParser.START_TAG -> suppressedDepth++
                    XmlPullParser.END_TAG -> suppressedDepth--
                }
                event = parser.next()
                continue
            }
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (stack.size >= MAX_STACK_DEPTH) {
                        output.error = "章节嵌套过深，部分内容已跳过"
                        suppressedDepth = 1
                        event = parser.next()
                        continue
                    }
                    val tag = EpubXml.lowerLocal(parser.name)
                    attributes.read(parser)
                    val parent = stack.lastOrNull()
                    val skipping = (parent?.skipping == true) || isSkipped(tag)
                    val frame = Frame(tag, attributes, parent, skipping)
                    if (!skipping) {
                        val style = cascade.compute(frame, parent?.style)
                        frame.style = style
                        if (style.display == "none") frame.skipping = true
                        val block = blockTag(tag)
                        frame.block = block
                        frame.owner = if (block) style else parent?.owner
                        frame.heading = if (block) EpubStyleResolver.headingLevel(tag) else (parent?.heading ?: 0)
                        if (block) output.flush()
                        if (attributes.id.isNotEmpty()) output.anchor(attributes.id)
                        when (tag) {
                            "br" -> {
                                output.append("\n", style, frame.owner, frame.heading)
                                // 与旧实现一致：br/hr/img 是叶子，不再处理子节点。
                                frame.skipping = true
                            }
                            "hr" -> {
                                output.flush()
                                val line = Block.hr()
                                applyBlockStyle(line, style)
                                output.chapter.blocks.add(line)
                                frame.skipping = true
                            }
                            "img", "image" -> {
                                output.flush()
                                // <img src> 与 SVG 包装的 <image xlink:href> 都是正文插图；DOM 已去掉
                                // 命名空间前缀，xlink:href 在这里就是 href。片段引用 (#id) 不是图片。
                                val src = attributes.src.ifEmpty { attributes.href }
                                if (src.isNotEmpty() && !src.startsWith("#") && ':' !in src && !src.startsWith("//")) {
                                    val image = Block.image(EpubPathResolver.resolve(baseDir, src))
                                    applyBlockStyle(image, style)
                                    output.chapter.blocks.add(image)
                                }
                                frame.skipping = true
                            }
                        }
                    }
                    stack.add(frame)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    val frame = stack.lastOrNull()
                    if (frame == null) {
                        if (rootStyle == null) rootStyle = cascade.compute(RootTarget, null)
                        appendText(parser.text, rootStyle, null, 0, output)
                    } else if (!frame.skipping) {
                        val style = frame.style
                        if (style != null) appendText(parser.text, style, frame.owner, frame.heading, output)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (stack.isNotEmpty()) {
                        val frame = stack.removeAt(stack.lastIndex)
                        if (frame.block) output.flush()
                    }
                }
            }
            event = parser.next()
        }
    }

    private fun appendText(
        raw: String?,
        style: ComputedStyle,
        owner: ComputedStyle?,
        heading: Int,
        output: TextBlocks,
    ) {
        var text = collapse(raw)
        if (text.isEmpty()) return
        val last = output.buffer.lastOrNull()
        if (text[0] == ' ' && (last == null || last == ' ' || last == '\n')) {
            text = text.substring(1)
        }
        output.append(text, style, owner, heading)
    }

    /** 渲染栈的一帧，同时充当选择器匹配的祖先节点。 */
    private class Frame(
        override val tag: String,
        override val elementId: String,
        override val classList: String,
        override val inlineStyle: String,
        override val parentTarget: Frame?,
        var skipping: Boolean,
    ) : MatchTarget {
        var style: ComputedStyle? = null
        var owner: ComputedStyle? = null
        var heading = 0
        var block = false

        constructor(tag: String, attributes: Attributes, parent: Frame?, skipping: Boolean) : this(
            tag, attributes.id, attributes.classes, attributes.style, parent, skipping,
        )
    }

    /** 一次只取需要的属性，避免为每个标签建一张 Map。 */
    private class Attributes {
        var id = ""
        var classes = ""
        var style = ""
        var src = ""
        var href = ""
        var rel = ""

        fun read(parser: XmlPullParser) {
            id = ""
            classes = ""
            style = ""
            src = ""
            href = ""
            rel = ""
            for (index in 0 until parser.attributeCount) {
                val name = EpubXml.local(parser.getAttributeName(index))
                val value = parser.getAttributeValue(index) ?: continue
                when {
                    name.equals("id", true) -> id = value
                    name.equals("class", true) -> classes = value
                    name.equals("style", true) -> style = value
                    name.equals("src", true) -> src = value
                    name.equals("href", true) -> href = value
                    name.equals("rel", true) -> rel = value
                }
            }
        }
    }

    /** StyleSpan normally ORs with the base font; an exact span also permits normal inside bold headings. */
    private class ComputedStyleSpan(private val exactStyle: Int) : StyleSpan(exactStyle) {
        // 绘制/测量时同一章节通常复用同一套 TextPaint，记忆化避免每帧重建 Typeface。
        private var cachedBase: Typeface? = null
        private var cachedFace: Typeface? = null

        private fun apply(paint: TextPaint) {
            val base = paint.typeface
            val face = if (base === cachedBase && cachedFace != null) {
                cachedFace
            } else {
                Typeface.create(base, exactStyle).also {
                    cachedBase = base
                    cachedFace = it
                }
            }
            paint.typeface = face
            paint.setFakeBoldText(false)
            paint.setTextSkewX(0f)
        }

        override fun updateDrawState(paint: TextPaint) = apply(paint)

        override fun updateMeasureState(paint: TextPaint) = apply(paint)
    }

    private class TextBlocks(val chapter: Chapter) {
        val buffer = SpannableStringBuilder()
        var error: String? = null
        var overflow = false
        private var producedChars = 0
        private var blockStyle: ComputedStyle? = null
        private var heading = 0
        private val inlineSpans = InlineStyleTracker { range -> applyInlineSpan(range) }

        fun append(text: String, style: ComputedStyle, owner: ComputedStyle?, level: Int) {
            if (text.isEmpty() || overflow) return
            if (producedChars + buffer.length + text.length > MAX_CHAPTER_CHARS) {
                overflow = true
                return
            }
            if (buffer.isEmpty()) {
                blockStyle = owner ?: style
                heading = level
                inlineSpans.reset()
            }
            val base = owner ?: blockStyle ?: style
            val scale = EpubFontScale.relative(style.fontSize, base.fontSize)
            inlineSpans.append(
                offset = buffer.length,
                exactStyle = exactStyleOf(style),
                underlined = style.textDecoration?.contains("underline") == true &&
                    base.textDecoration?.contains("underline") != true,
                fontScale = scale,
            )
            buffer.append(text) // CSS indentation never inserts characters into the searchable text.
        }

        fun anchor(id: String) {
            if (id.isEmpty() || id in chapter.anchors) return
            chapter.anchors[id] = chapter.chars + buffer.length
        }

        fun flush() {
            if (overflow && buffer.isEmpty()) return
            // Adjacent text with the same style shares one span. Different attributes
            // are tracked independently so a bold change does not split a size span.
            inlineSpans.finish(buffer.length)
            // 直接用字符扫描判断“这一块有没有正文”，避免为每个段落先 toString()
            // 复制一份完整字符串（大章节下是成百上千次无谓分配）。
            if (hasVisibleText(buffer) && chapter.blocks.size < MAX_CHAPTER_BLOCKS) {
                val copy = SpannableStringBuilder(buffer)
                val block = if (heading > 0) Block.heading(copy, heading) else Block.text(copy)
                blockStyle?.let { applyBlockStyle(block, it) }
                chapter.blocks.add(block)
                chapter.chars += copy.length
                producedChars += copy.length
            } else if (hasVisibleText(buffer)) {
                overflow = true
            }
            buffer.clear()
            buffer.clearSpans()
            blockStyle = null
            heading = 0
        }

        private fun applyInlineSpan(range: InlineSpanRange) {
            when (range.kind) {
                InlineSpanKind.BOLD_ITALIC -> buffer.setSpan(
                    ComputedStyleSpan(range.style), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                InlineSpanKind.UNDERLINE -> buffer.setSpan(
                    UnderlineSpan(), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                InlineSpanKind.RELATIVE_SIZE -> buffer.setSpan(
                    RelativeSizeSpan(range.scale), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
    }

    private companion object {
        // Admission limits bound source-byte equivalents and rule counts; larger sheets parse in full.
        const val CSS_CACHE_MAX_ENTRIES = 8
        const val CSS_CACHE_MAX_BYTES = 256 * 1024
        const val CSS_CACHE_MAX_RULES = 2048
        const val CSS_CACHE_MAX_SHEET_MAX_BYTES = 64 * 1024

        val BLOCK_TAGS = hashSetOf(
            "body", "p", "div", "li", "blockquote", "section", "article", "header", "footer",
            "main", "aside", "nav", "ul", "ol", "dl", "dt", "dd", "pre", "figure", "figcaption",
            "table", "tr", "td", "th", "address",
        )

        val RootTarget: MatchTarget = object : MatchTarget {
            override val tag = ""
            override val elementId = ""
            override val classList = ""
            override val inlineStyle = ""
            override val parentTarget: MatchTarget? = null
        }

        fun isSkipped(tag: String): Boolean = when (tag) {
            "head", "style", "script", "title", "link", "meta" -> true
            else -> false
        }

        const val MAX_STACK_DEPTH = 256
        const val MAX_CHAPTER_CHARS = Limits.MAX_CHAPTER_CHARS
        const val MAX_CHAPTER_BLOCKS = Limits.MAX_CHAPTER_BLOCKS
        const val MAX_INLINE_CSS_CHARS = 256 * 1024
        const val MAX_CSS_RULES_PER_CHAPTER = 4096
        const val MAX_CSS_SOURCE_BYTES = 512 * 1024

        fun blockTag(tag: String): Boolean = EpubStyleResolver.headingLevel(tag) > 0 || tag in BLOCK_TAGS

        fun exactStyleOf(style: ComputedStyle): Int =
            (if (style.bold) Typeface.BOLD else Typeface.NORMAL) or
                (if (style.italic) Typeface.ITALIC else Typeface.NORMAL)

        fun applyBlockStyle(block: Block, style: ComputedStyle) {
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
        }

        fun hasVisibleText(text: CharSequence): Boolean {
            for (index in text.indices) {
                if (!text[index].isWhitespace()) return true
            }
            return false
        }

        /** 与 `[\\t\\n\\r\\f ]+ → " "` 等价；没有需要折叠的空白时直接返回原串。 */
        fun collapse(raw: String?): String {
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

        fun isHtmlSpace(ch: Char): Boolean =
            ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000c'
    }
}
