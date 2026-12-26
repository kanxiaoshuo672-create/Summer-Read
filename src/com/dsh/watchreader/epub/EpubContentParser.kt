package com.dsh.watchreader.epub

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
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

internal enum class InlineSpanKind {
    BOLD_ITALIC,
    UNDERLINE,
    RELATIVE_SIZE,
    FONT_FAMILY,
    VERTICAL_ALIGN,
}

internal data class InlineSpanRange(
    val kind: InlineSpanKind,
    val start: Int,
    val end: Int,
    val style: Int = 0,
    val scale: Float = 1f,
    val value: String? = null,
)

/** Marker span carrying a CSS family until ReaderChapterLayout resolves a Typeface. */
internal class EpubFontFamilySpan(
    val family: String,
    private val resolved: Typeface? = null,
) : MetricAffectingSpan() {
    private fun apply(paint: TextPaint) {
        val typeface = resolved ?: return
        paint.typeface = Typeface.create(typeface, paint.typeface?.style ?: Typeface.NORMAL)
    }

    override fun updateDrawState(paint: TextPaint) = apply(paint)

    override fun updateMeasureState(paint: TextPaint) = apply(paint)
}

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
    private var familyStart = -1
    private var spanFamily: String? = null
    private var verticalStart = -1
    private var spanVertical: String? = null

    fun reset() {
        styleStart = 0
        spanStyle = -1
        underlineStart = -1
        scaleStart = -1
        spanScale = 1f
        familyStart = -1
        spanFamily = null
        verticalStart = -1
        spanVertical = null
    }

    fun append(
        offset: Int,
        exactStyle: Int,
        underlined: Boolean,
        fontScale: Float,
        fontFamily: String? = null,
        verticalAlign: String? = null,
    ) {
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
        if (fontFamily != null) {
            if (familyStart < 0) {
                familyStart = offset
                spanFamily = fontFamily
            } else if (fontFamily != spanFamily) {
                if (familyStart < offset) {
                    emit(InlineSpanRange(InlineSpanKind.FONT_FAMILY, familyStart, offset, value = spanFamily))
                }
                familyStart = offset
                spanFamily = fontFamily
            }
        } else if (familyStart >= 0) {
            if (familyStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.FONT_FAMILY, familyStart, offset, value = spanFamily))
            }
            familyStart = -1
            spanFamily = null
        }
        if (verticalAlign != null) {
            if (verticalStart < 0) {
                verticalStart = offset
                spanVertical = verticalAlign
            } else if (verticalAlign != spanVertical) {
                if (verticalStart < offset) {
                    emit(InlineSpanRange(InlineSpanKind.VERTICAL_ALIGN, verticalStart, offset, value = spanVertical))
                }
                verticalStart = offset
                spanVertical = verticalAlign
            }
        } else if (verticalStart >= 0) {
            if (verticalStart < offset) {
                emit(InlineSpanRange(InlineSpanKind.VERTICAL_ALIGN, verticalStart, offset, value = spanVertical))
            }
            verticalStart = -1
            spanVertical = null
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
        if (familyStart >= 0 && familyStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.FONT_FAMILY, familyStart, offset, value = spanFamily))
        }
        if (verticalStart >= 0 && verticalStart < offset) {
            emit(InlineSpanRange(InlineSpanKind.VERTICAL_ALIGN, verticalStart, offset, value = spanVertical))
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
    private val onFontFace: (EpubFontFace) -> Unit = {},
    private val checkCancelled: () -> Unit,
) {
    private class CachedCss(val rules: List<CssRule>, val faces: List<EpubFontFace>, val bytes: Int)

    private val cssCache = EpubCssCache<String, CachedCss>(
        CSS_CACHE_MAX_ENTRIES, CSS_CACHE_MAX_BYTES, CSS_CACHE_MAX_RULES, CSS_CACHE_MAX_SHEET_MAX_BYTES,
        CachedCss::bytes, { it.rules.size },
    )

    /**
     * @param open 本章 XHTML 的流工厂；两遍解析各打开一次，调用方负责保证返回新的流。
     */
    fun parse(open: () -> InputStream?, baseDir: String, chapter: Chapter, chapterIndex: Int = -1) {
        val rules = mutableListOf<CssRule>()
        open()?.use {
            collectCss(
                it, baseDir, rules,
                footnotes = chapter.footnotes,
                chapterIndex = chapterIndex,
            )
        }
        val cascade = Cascade(CssIndex(rules))
        val output = TextBlocks(chapter)
        open()?.use { render(it, cascade, output, baseDir) }
        output.flush()
        output.closeLinks()
        output.error?.let { chapter.error = it }
        if (output.overflow) chapter.error = "本章内容超过阅读器上限，已截断"
    }

    fun clearCache() {
        cssCache.clear()
    }

    private fun externalCss(path: String, maxRules: Int): List<CssRule> {
        if (maxRules <= 0) return emptyList()
        cssCache[path]?.let { cached ->
            cached.faces.forEach(onFontFace)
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
        val css = String(bytes, Charsets.UTF_8)
        val rules = mutableListOf<CssRule>()
        EpubCssParser.parse(css, rules, checkCancelled, MAX_CSS_RULES_PER_CHAPTER)
        val faces = EpubCssParser.fontFaces(css, EpubPathResolver.directory(path))
        faces.forEach(onFontFace)
        val size = bytes.size
        // Cache admission is bounded and never truncates source or changes cascade order.
        cssCache.putIfCacheable(path, CachedCss(rules, faces, size), size)
        return rules
    }

    /**
     * 第一遍：收集样式表与脚注目标。正文仍然不建树。
     *
     * 可见性放宽为 internal 仅用于 Host 测试样式预算；生产调用仍只有 [parse]。
     */
    internal fun collectCss(
        input: InputStream,
        baseDir: String,
        rules: MutableList<CssRule>,
        footnotes: MutableMap<String, EpubFootnote>? = null,
        chapterIndex: Int = -1,
    ) {
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        val attributes = Attributes()
        val sheet = StringBuilder()
        var inStyle = false
        var inScript = false
        var inHead = false
        var cssTruncated = false
        var depth = 0
        var captureStartDepth = -1
        var captureId = ""
        var capture: EpubFootnoteCapture? = null
        val containerDepths = ArrayList<Int>(2)
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            checkCancelled()
            when (event) {
                XmlPullParser.START_TAG -> {
                    depth++
                    val tag = EpubXml.lowerLocal(parser.name)
                    attributes.read(parser)
                    if (tag == "head") inHead = true
                    if (tag == "script") inScript = true
                    if (tag == "style") {
                        inStyle = true
                        sheet.setLength(0)
                    } else if (!inStyle && tag == "link") {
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
                    if (footnotes != null && !inHead && !inStyle && !inScript) {
                        val container = isFootnoteContainer(tag, attributes)
                        if (container) containerDepths.add(depth)
                        if (capture == null) {
                            val target = !container &&
                                (isFootnoteTarget(tag, attributes) ||
                                    (containerDepths.isNotEmpty() && tag in FOOTNOTE_ITEM_TAGS &&
                                        attributes.id.isNotEmpty()))
                            if (target && attributes.id.isNotEmpty() &&
                                footnotes.size < MAX_FOOTNOTES_PER_CHAPTER
                            ) {
                                captureStartDepth = depth
                                captureId = attributes.id
                                capture = EpubFootnoteCapture()
                            }
                        } else if (isBlockTag(tag) || tag == "br") {
                            capture.paragraphBreak()
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    if (inStyle) {
                        val text = parser.text ?: ""
                        if (sheet.length + text.length <= MAX_INLINE_CSS_CHARS) {
                            sheet.append(text)
                        } else if (!cssTruncated) {
                            cssTruncated = true
                            AppLog.d("EpubContent", "inline css truncated")
                        }
                    } else if (capture != null && !inHead && !inScript) {
                        capture.append(parser.text)
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = EpubXml.lowerLocal(parser.name)
                    if (capture != null) {
                        if (depth == captureStartDepth) {
                            val content = capture.finish()
                            if (content.isNotEmpty() && footnotes != null && captureId !in footnotes &&
                                footnotes.size < MAX_FOOTNOTES_PER_CHAPTER
                            ) {
                                footnotes[captureId] = EpubFootnote(captureId, content, chapterIndex)
                            }
                            capture = null
                            captureStartDepth = -1
                            captureId = ""
                        } else if (isBlockTag(tag) || tag == "br") {
                            capture.paragraphBreak()
                        }
                    }
                    if (containerDepths.lastOrNull() == depth) containerDepths.removeAt(containerDepths.lastIndex)
                    if (tag == "style" && inStyle) {
                        // EpubCssParser.parse(maxRules) is an absolute rule-list cap
                        // (checked against rules.size), so every <style> block shares the
                        // chapter budget instead of refilling it.
                        val css = sheet.toString()
                        val ruleLimit = MAX_CSS_RULES_PER_CHAPTER
                        EpubCssParser.parse(css, rules, checkCancelled, ruleLimit)
                        EpubCssParser.fontFaces(css, baseDir).forEach(onFontFace)
                        inStyle = false
                    }
                    if (tag == "script") inScript = false
                    if (tag == "head") inHead = false
                    depth--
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
        var tableBuilder: EpubTableBuilder? = null
        var tableStyle: ComputedStyle? = null
        var svgDepth = 0
        var svgXml: StringBuilder? = null
        var svgBaseDir = baseDir
        var svgNodes = 0
        var svgTruncated = false
        var svgHadImage = false
        var svgHasVector = false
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

                    // A table owns all descendants until its matching end tag. The
                    // table builder keeps row/cell structure without building a DOM.
                    val activeTable = tableBuilder
                    if (activeTable != null) {
                        if (isSkipped(tag)) activeTable.ignoreDepth++
                        when {
                            tag == "table" -> {
                                activeTable.nestedTables++
                                activeTable.paragraphBreak()
                            }
                            activeTable.nestedTables > 0 -> {
                                if (tag == "br") activeTable.paragraphBreak()
                            }
                            tag == "tr" -> activeTable.startRow()
                            tag == "td" || tag == "th" -> activeTable.startCell(
                                header = tag == "th",
                                colSpan = attributes.colspan.toIntOrNull() ?: 1,
                                rowSpan = attributes.rowspan.toIntOrNull() ?: 1,
                            )
                            tag == "br" -> activeTable.paragraphBreak()
                            tag == "img" || tag == "image" -> {
                                val src = attributes.src.ifEmpty { attributes.href }
                                if (src.isNotEmpty() && !src.startsWith("#") && ':' !in src &&
                                    !src.startsWith("//")
                                ) activeTable.appendText("[图片]")
                            }
                            tag == "svg" -> activeTable.appendText("[SVG]")
                            isBlockTag(tag) -> activeTable.paragraphBreak()
                        }
                        stack.add(Frame(tag, attributes, parent, true).apply { block = blockTag(tag) })
                        event = parser.next()
                        continue
                    }

                    val skipping = (parent?.skipping == true) || isSkipped(tag)
                    val frame = Frame(tag, attributes, parent, skipping)
                    val container = isFootnoteContainer(tag, attributes)
                    val inheritedFootnote = parent?.footnoteContext ?: 0
                    frame.footnoteContext = inheritedFootnote + if (container) 1 else 0
                    val target = !skipping && !container && isFootnoteTarget(tag, attributes)
                    val skipContainer = !skipping && container
                    if (target || skipContainer) {
                        frame.skipping = true
                        frame.footnoteTarget = target
                        frame.block = blockTag(tag)
                        if (frame.block) output.flush()
                    }

                    // Inline SVG capture. Child <image> elements are still emitted as
                    // ordinary image blocks; the SVG is then not also drawn, avoiding
                    // double covers while preserving raster cover fallback.
                    if (!frame.skipping && tag == "svg") {
                        output.flush()
                        svgDepth = 1
                        svgXml = StringBuilder(256)
                        svgBaseDir = baseDir
                        svgNodes = 0
                        svgTruncated = false
                        svgHadImage = false
                        svgHasVector = false
                        svgTruncated = appendSvgStart(parser, svgXml, MAX_INLINE_SVG_CHARS)
                        frame.skipping = true
                        stack.add(frame)
                        event = parser.next()
                        continue
                    }
                    if (svgDepth > 0) {
                        svgDepth++
                        svgNodes++
                        if (svgNodes > MAX_SVG_NODES) svgTruncated = true
                        val xml = svgXml
                        if (xml != null && !svgTruncated) {
                            if (xml.length > MAX_INLINE_SVG_CHARS ||
                                appendSvgStart(parser, xml, MAX_INLINE_SVG_CHARS) == true
                            ) {
                                svgTruncated = true
                            }
                        }
                        if (tag == "image" || tag == "img") {
                            val src = attributes.src.ifEmpty { attributes.href }
                            if (src.isNotEmpty() && !src.startsWith("#") && ':' !in src &&
                                !src.startsWith("//")
                            ) {
                                output.flush()
                                val image = Block.image(EpubPathResolver.resolve(svgBaseDir, src))
                                output.chapter.blocks.add(image)
                                svgHadImage = true
                            }
                        }
                        if (tag in SVG_VECTOR_TAGS) svgHasVector = true
                        frame.skipping = true
                        stack.add(frame)
                        event = parser.next()
                        continue
                    }

                    if (!frame.skipping) {
                        val style = cascade.compute(frame, parent?.style)
                        frame.style = style
                        if (style.display == "none") frame.skipping = true
                        val block = blockTag(tag)
                        frame.block = block
                        frame.owner = if (block) style else parent?.owner
                        frame.heading = if (block) EpubStyleResolver.headingLevel(tag) else (parent?.heading ?: 0)
                        if (block) output.flush()

                        if (!frame.skipping && tag == "table") {
                            tableBuilder = EpubTableBuilder()
                            tableStyle = style
                            output.clearListMarker()
                            frame.skipping = true
                            // A table's children are routed to the builder, not text blocks.
                            frame.block = true
                            stack.add(frame)
                            event = parser.next()
                            continue
                        }
                        if (!frame.skipping) {
                            if (tag == "ul" || tag == "ol") {
                                output.clearListMarker()
                                val depth = (parent?.listDepth ?: 0) + 1
                                frame.listState = ListState(
                                    ordered = tag == "ol",
                                    next = if (tag == "ol") attributes.start.toIntOrNull()?.coerceIn(1, 999_999) ?: 1 else 1,
                                    depth = depth,
                                )
                                frame.listDepth = depth
                            } else if (tag == "li") {
                                val list = nearestList(parent)
                                if (list != null) {
                                    val marker = if (list.ordered) {
                                        "${list.next++}."
                                    } else {
                                        when ((list.depth - 1) % 3) {
                                            0 -> "•"
                                            1 -> "◦"
                                            else -> "▪"
                                        }
                                    }
                                    frame.listDepth = list.depth
                                    output.setListMarker(marker, list.depth)
                                } else {
                                    frame.listDepth = parent?.listDepth ?: 0
                                }
                            } else {
                                frame.listDepth = parent?.listDepth ?: 0
                            }
                        } else {
                            frame.listDepth = parent?.listDepth ?: 0
                        }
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
                            "a" -> {
                                if (attributes.href.isNotEmpty() && !frame.skipping) {
                                    output.beginLink(attributes.href, isNoteref(attributes))
                                    frame.linkStarted = true
                                }
                            }
                        }
                    } else {
                        frame.listDepth = parent?.listDepth ?: 0
                    }
                    stack.add(frame)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    val activeTable = tableBuilder
                    if (activeTable != null) {
                        activeTable.appendText(parser.text)
                    } else if (svgDepth > 0) {
                        val xml = svgXml
                        if (xml != null && !svgTruncated) {
                            if (appendSvgText(xml, parser.text, MAX_INLINE_SVG_CHARS)) svgTruncated = true
                        }
                    } else {
                        val frame = stack.lastOrNull()
                        if (frame == null) {
                            if (rootStyle == null) rootStyle = cascade.compute(RootTarget, null)
                            appendText(parser.text, rootStyle, null, 0, output)
                        } else if (!frame.skipping) {
                            val style = frame.style
                            if (style != null) appendText(parser.text, style, frame.owner, frame.heading, output)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = EpubXml.lowerLocal(parser.name)
                    val activeTable = tableBuilder
                    if (activeTable != null) {
                        if (isSkipped(tag)) activeTable.ignoreDepth = (activeTable.ignoreDepth - 1).coerceAtLeast(0)
                        when {
                            tag == "table" -> {
                                if (activeTable.nestedTables > 0) {
                                    activeTable.nestedTables--
                                    activeTable.paragraphBreak()
                                } else {
                                    val table = activeTable.finish()
                                    val style = tableStyle
                                    if (table != null && style != null) output.addTable(table, style)
                                    tableBuilder = null
                                    tableStyle = null
                                }
                            }
                            activeTable.nestedTables > 0 -> if (tag == "br") activeTable.paragraphBreak()
                            tag == "td" || tag == "th" -> activeTable.endCell()
                            tag == "tr" -> activeTable.endRow()
                            tag == "br" -> activeTable.paragraphBreak()
                            isBlockTag(tag) -> activeTable.paragraphBreak()
                        }
                        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                        event = parser.next()
                        continue
                    }
                    if (svgDepth > 0) {
                        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                        val xml = svgXml
                        if (xml != null && !svgTruncated) {
                            if (appendSvgEnd(xml, tag, MAX_INLINE_SVG_CHARS)) svgTruncated = true
                        }
                        svgDepth--
                        if (svgDepth == 0) {
                            if (xml != null && !svgTruncated && !svgHadImage && svgHasVector) {
                                output.addInlineSvg(xml.toString(), svgBaseDir)
                            }
                            svgXml = null
                            svgTruncated = false
                            svgHadImage = false
                            svgHasVector = false
                        }
                        event = parser.next()
                        continue
                    }
                    if (stack.isNotEmpty()) {
                        val frame = stack.removeAt(stack.lastIndex)
                        if (frame.linkStarted) output.endLink()
                        if (frame.block) output.flush()
                        if (tag == "li") output.clearListMarker()
                    }
                }
            }
            event = parser.next()
        }
        // A malformed but readable XHTML tail may leave a table open; keep the
        // rows/cells already collected instead of discarding the whole chapter.
        val partialTable = tableBuilder
        if (partialTable != null) {
            val table = partialTable.finish()
            val style = tableStyle
            if (table != null && style != null) output.addTable(table, style)
            tableBuilder = null
            tableStyle = null
        }
    }

    private fun nearestList(frame: Frame?): ListState? {
        var current = frame
        while (current != null) {
            current.listState?.let { return it }
            current = current.parentTarget
        }
        return null
    }

    /**
     * Serializes the small, safe subset of SVG needed for inline EPUB images. Node and
     * text limits are enforced while writing; the renderer enforces node/depth caps
     * again and never executes scripts or fetches URLs.
     */
    private fun appendSvgStart(parser: XmlPullParser, builder: StringBuilder, limit: Int): Boolean {
        if (builder.length > limit) return true
        builder.append('<').append(EpubXml.lowerLocal(parser.name))
        for (index in 0 until parser.attributeCount) {
            val value = parser.getAttributeValue(index) ?: continue
            val name = parser.getAttributeName(index)
            builder.append(' ').append(name).append("=\"").append(escapeXmlAttr(value)).append('"')
        }
        builder.append('>')
        return builder.length > limit
    }

    private fun appendSvgText(builder: StringBuilder, raw: String?, limit: Int): Boolean {
        if (raw.isNullOrEmpty()) return builder.length > limit
        if (builder.length > limit) return true
        builder.append(escapeXmlText(raw))
        return builder.length > limit
    }

    private fun appendSvgEnd(builder: StringBuilder, tag: String, limit: Int): Boolean {
        if (builder.length > limit) return true
        builder.append("</").append(tag).append('>')
        return builder.length > limit
    }

    private fun escapeXmlAttr(value: String): String = buildString(value.length) {
        for (ch in value) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\n' -> append("&#10;")
            '\r' -> append("&#13;")
            '\t' -> append("&#9;")
            else -> append(ch)
        }
    }

    private fun escapeXmlText(value: String): String = buildString(value.length) {
        for (ch in value) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            else -> append(ch)
        }
    }

    private fun appendText(
        raw: String?,
        style: ComputedStyle,
        owner: ComputedStyle?,
        heading: Int,
        output: TextBlocks,
    ) {
        val mode = style.whiteSpace ?: "normal"
        var text = when (mode) {
            "pre", "pre-wrap", "break-spaces" -> raw?.replace("\r\n", "\n")?.replace('\r', '\n') ?: ""
            "pre-line" -> collapsePreLine(raw)
            else -> collapse(raw)
        }
        if (text.isEmpty()) return
        if (mode != "pre" && mode != "pre-wrap" && mode != "break-spaces") {
            val last = output.buffer.lastOrNull()
            if (text[0] == ' ' && (last == null || last == ' ' || last == '\n')) {
                text = text.substring(1)
            }
        }
        if (text.isEmpty()) return
        output.append(text, style, owner, heading)
    }

    private fun collapsePreLine(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val out = StringBuilder(raw.length)
        var pendingSpace = false
        var index = 0
        while (index < raw.length) {
            val ch = raw[index]
            when {
                ch == '\r' || ch == '\n' -> {
                    if (ch == '\r' && index + 1 < raw.length && raw[index + 1] == '\n') index++
                    if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                    pendingSpace = false
                }
                ch == ' ' || ch == '\t' || ch == '\u000c' -> pendingSpace = true
                else -> {
                    if (pendingSpace && out.isNotEmpty() && out.last() != '\n') out.append(' ')
                    pendingSpace = false
                    out.append(ch)
                }
            }
            index++
        }
        return out.toString()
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
        var listState: ListState? = null
        var listDepth: Int = parentTarget?.listDepth ?: 0
        var linkStarted = false
        var footnoteContext: Int = parentTarget?.footnoteContext ?: 0
        var footnoteTarget = false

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

    private class ListState(val ordered: Boolean, var next: Int, val depth: Int)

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
        private var inlineSvgChars = 0
        private var blockStyle: ComputedStyle? = null
        private var heading = 0
        private var pendingListMarker: String? = null
        private var pendingListDepth = 0
        private var linkStart = -1
        private var linkHref = ""
        private var linkNoteref = false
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
            val family = style.fontFamily?.takeIf { it.isNotEmpty() && it != base.fontFamily }
            val vertical = style.verticalAlign?.takeIf { it == "super" || it == "sub" }
            inlineSpans.append(
                offset = buffer.length,
                exactStyle = exactStyleOf(style),
                underlined = style.textDecoration?.contains("underline") == true &&
                    base.textDecoration?.contains("underline") != true,
                fontScale = scale,
                fontFamily = family,
                verticalAlign = vertical,
            )
            buffer.append(text) // CSS indentation never inserts characters into the searchable text.
        }

        fun anchor(id: String) {
            if (id.isEmpty() || id in chapter.anchors) return
            chapter.anchors[id] = chapter.chars + buffer.length
        }

        fun setListMarker(marker: String, depth: Int) {
            if (marker.isEmpty()) return
            pendingListMarker = marker
            pendingListDepth = depth.coerceAtLeast(1)
        }

        fun clearListMarker() {
            pendingListMarker = null
            pendingListDepth = 0
        }

        fun beginLink(href: String, noteref: Boolean) {
            if (linkStart >= 0) return
            linkStart = chapter.chars + buffer.length
            linkHref = href
            linkNoteref = noteref
        }

        fun endLink() {
            if (linkStart < 0) return
            val end = chapter.chars + buffer.length
            if (end > linkStart && chapter.links.size < MAX_LINKS_PER_CHAPTER) {
                chapter.links.add(
                    EpubLinkSpan(
                        start = linkStart,
                        end = end,
                        href = linkHref,
                        noteref = linkNoteref,
                    ),
                )
            }
            linkStart = -1
            linkHref = ""
            linkNoteref = false
        }

        fun closeLinks() {
            endLink()
        }

        fun addTable(table: EpubTable, style: ComputedStyle) {
            if (overflow || table.isEmpty) return
            val length = table.plainText.length
            if (producedChars + length > MAX_CHAPTER_CHARS || chapter.blocks.size >= MAX_CHAPTER_BLOCKS) {
                overflow = true
                return
            }
            val block = Block.table(table)
            applyBlockStyle(block, style)
            chapter.blocks.add(block)
            chapter.chars += length
            producedChars += length
        }

        fun addInlineSvg(xml: String, baseDir: String) {
            if (overflow || xml.isEmpty() || chapter.blocks.size >= MAX_CHAPTER_BLOCKS) {
                if (chapter.blocks.size >= MAX_CHAPTER_BLOCKS) overflow = true
                return
            }
            if (inlineSvgChars + xml.length > MAX_INLINE_SVG_TOTAL_CHARS) return
            inlineSvgChars += xml.length
            chapter.blocks.add(Block.inlineSvg(xml, baseDir))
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
                pendingListMarker?.let {
                    block.listMarker = it
                    block.listDepth = pendingListDepth
                }
                pendingListMarker = null
                pendingListDepth = 0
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
                InlineSpanKind.FONT_FAMILY -> range.value?.let {
                    buffer.setSpan(
                        EpubFontFamilySpan(it), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                InlineSpanKind.VERTICAL_ALIGN -> when (range.value) {
                    "super" -> buffer.setSpan(
                        SuperscriptSpan(), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    "sub" -> buffer.setSpan(
                        SubscriptSpan(), range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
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
        const val MAX_INLINE_SVG_CHARS = 256 * 1024
        const val MAX_INLINE_SVG_TOTAL_CHARS = 512 * 1024
        const val MAX_LINKS_PER_CHAPTER = 4096
        const val MAX_FOOTNOTES_PER_CHAPTER = 256
        const val MAX_SVG_NODES = 4096
        val FOOTNOTE_ITEM_TAGS = hashSetOf("li", "p", "div", "aside", "dd")
        val SVG_VECTOR_TAGS = hashSetOf(
            "path", "rect", "circle", "ellipse", "line", "polyline", "polygon",
        )

        fun blockTag(tag: String): Boolean = EpubStyleResolver.headingLevel(tag) > 0 || tag in BLOCK_TAGS

        fun isBlockTag(tag: String): Boolean = blockTag(tag)

        fun isFootnoteContainer(tag: String, attributes: Attributes): Boolean {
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

        fun isFootnoteTarget(tag: String, attributes: Attributes): Boolean {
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

        fun isNoteref(attributes: Attributes): Boolean {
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
            block.fontFamily = style.fontFamily
            block.letterSpacing = style.letterSpacing
            block.wordSpacing = style.wordSpacing
            block.whiteSpace = style.whiteSpace
            block.paddingLeft = style.paddingLeft
            block.paddingRight = style.paddingRight
            block.paddingTop = style.paddingTop
            block.paddingBottom = style.paddingBottom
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
