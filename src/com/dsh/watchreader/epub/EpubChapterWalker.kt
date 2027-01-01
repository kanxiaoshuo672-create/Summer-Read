package com.dsh.watchreader.epub

import com.dsh.watchreader.Block
import java.io.InputStream
import org.xmlpull.v1.XmlPullParser

/**
 * 第二遍流式渲染：边解析边出块，祖先链只保留当前深度。
 *
 * 与 [EpubContentParser] 的样式收集分离，便于单独维护 HTML 事件到块的映射、
 * 表格结构和内联 SVG 捕获。解析顺序与限额与拆分前保持一致。
 */
internal class EpubChapterWalker(
    private val cascade: Cascade,
    private val output: EpubTextBlocks,
    private val baseDir: String,
    private val checkCancelled: () -> Unit,
) {
    private val parser = EpubXml.parser()
    private val stack = ArrayList<Frame>(24)
    private val attributes = EpubAttributes()
    private var rootStyle: ComputedStyle? = null
    private var suppressedDepth = 0
    private var tableBuilder: EpubTableBuilder? = null
    private var tableStyle: ComputedStyle? = null
    private var svgDepth = 0
    private var svgXml: StringBuilder? = null
    private var svgBaseDir = baseDir
    private var svgNodes = 0
    private var svgTruncated = false
    private var svgHadImage = false
    private var svgHasVector = false

    fun render(input: InputStream) {
        parser.setInput(input, null)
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
            event = when (event) {
                XmlPullParser.START_TAG -> handleStartTag()
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    handleText()
                    parser.next()
                }
                XmlPullParser.END_TAG -> handleEndTag()
                else -> parser.next()
            }
        }
        flushPartialTable()
    }

    private fun handleStartTag(): Int {
        if (stack.size >= MAX_STACK_DEPTH) {
            output.error = "章节嵌套过深，部分内容已跳过"
            suppressedDepth = 1
            return parser.next()
        }
        val tag = EpubXml.lowerLocal(parser.name)
        attributes.read(parser)
        val parent = stack.lastOrNull()

        // A table owns all descendants until its matching end tag. The
        // table builder keeps row/cell structure without building a DOM.
        val activeTable = tableBuilder
        if (activeTable != null) {
            handleTableStart(tag, activeTable)
            stack.add(Frame(tag, attributes, parent, true).apply { block = blockTag(tag) })
            return parser.next()
        }

        val frame = createFrame(tag, parent)
        // Inline SVG capture. Child <image> elements are still emitted as
        // ordinary image blocks; the SVG is then not also drawn, avoiding
        // double covers while preserving raster cover fallback.
        if (!frame.skipping && tag == "svg") {
            beginSvgCapture(frame)
            stack.add(frame)
            return parser.next()
        }
        if (svgDepth > 0) {
            captureSvgChild(tag, frame)
            stack.add(frame)
            return parser.next()
        }

        handleRegularStart(tag, frame, parent)
        stack.add(frame)
        return parser.next()
    }

    private fun createFrame(tag: String, parent: Frame?): Frame {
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
        return frame
    }

    private fun handleTableStart(tag: String, table: EpubTableBuilder) {
        if (isSkipped(tag)) table.ignoreDepth++
        when {
            tag == "table" -> {
                table.nestedTables++
                table.paragraphBreak()
            }
            table.nestedTables > 0 -> {
                if (tag == "br") table.paragraphBreak()
            }
            tag == "tr" -> table.startRow()
            tag == "td" || tag == "th" -> table.startCell(
                header = tag == "th",
                colSpan = attributes.colspan.toIntOrNull() ?: 1,
                rowSpan = attributes.rowspan.toIntOrNull() ?: 1,
            )
            tag == "br" -> table.paragraphBreak()
            tag == "img" || tag == "image" -> {
                val src = attributes.src.ifEmpty { attributes.href }
                if (src.isNotEmpty() && !src.startsWith("#") && ':' !in src &&
                    !src.startsWith("//")
                ) table.appendText("[图片]")
            }
            tag == "svg" -> table.appendText("[SVG]")
            isBlockTag(tag) -> table.paragraphBreak()
        }
    }

    private fun beginSvgCapture(frame: Frame) {
        output.flush()
        svgDepth = 1
        val xml = StringBuilder(256)
        svgXml = xml
        svgBaseDir = baseDir
        svgNodes = 0
        svgTruncated = false
        svgHadImage = false
        svgHasVector = false
        svgTruncated = appendSvgStart(parser, xml, MAX_INLINE_SVG_CHARS)
        frame.skipping = true
    }

    private fun captureSvgChild(tag: String, frame: Frame) {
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
    }

    private fun handleRegularStart(tag: String, frame: Frame, parent: Frame?) {
        if (frame.skipping) {
            frame.listDepth = parent?.listDepth ?: 0
            return
        }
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
            return
        }
        if (!frame.skipping) {
            applyListState(tag, frame, parent)
        } else {
            frame.listDepth = parent?.listDepth ?: 0
        }
        if (attributes.id.isNotEmpty()) output.anchor(attributes.id)
        handleLeafTag(tag, frame, style)
    }

    private fun applyListState(tag: String, frame: Frame, parent: Frame?) {
        when {
            tag == "ul" || tag == "ol" -> {
                output.clearListMarker()
                val depth = (parent?.listDepth ?: 0) + 1
                frame.listState = ListState(
                    ordered = tag == "ol",
                    next = if (tag == "ol") attributes.start.toIntOrNull()?.coerceIn(1, 999_999) ?: 1 else 1,
                    depth = depth,
                )
                frame.listDepth = depth
            }
            tag == "li" -> {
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
            }
            else -> frame.listDepth = parent?.listDepth ?: 0
        }
    }

    private fun handleLeafTag(tag: String, frame: Frame, style: ComputedStyle) {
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
    }

    private fun handleText() {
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
                val style = rootStyle
                    ?: cascade.compute(RootTarget, null).also { rootStyle = it }
                appendText(parser.text, style, null, 0, output)
            } else if (!frame.skipping) {
                val style = frame.style
                if (style != null) appendText(parser.text, style, frame.owner, frame.heading, output)
            }
        }
    }

    private fun handleEndTag(): Int {
        val tag = EpubXml.lowerLocal(parser.name)
        val activeTable = tableBuilder
        if (activeTable != null) {
            handleTableEnd(tag, activeTable)
            if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            return parser.next()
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
            return parser.next()
        }
        if (stack.isNotEmpty()) {
            val frame = stack.removeAt(stack.lastIndex)
            if (frame.linkStarted) output.endLink()
            if (frame.block) output.flush()
            if (tag == "li") output.clearListMarker()
        }
        return parser.next()
    }

    private fun handleTableEnd(tag: String, table: EpubTableBuilder) {
        if (isSkipped(tag)) table.ignoreDepth = (table.ignoreDepth - 1).coerceAtLeast(0)
        when {
            tag == "table" -> {
                if (table.nestedTables > 0) {
                    table.nestedTables--
                    table.paragraphBreak()
                } else {
                    val finished = table.finish()
                    val style = tableStyle
                    if (finished != null && style != null) output.addTable(finished, style)
                    tableBuilder = null
                    tableStyle = null
                }
            }
            table.nestedTables > 0 -> if (tag == "br") table.paragraphBreak()
            tag == "td" || tag == "th" -> table.endCell()
            tag == "tr" -> table.endRow()
            tag == "br" -> table.paragraphBreak()
            isBlockTag(tag) -> table.paragraphBreak()
        }
    }

    private fun flushPartialTable() {
        // A malformed but readable XHTML tail may leave a table open; keep the
        // rows/cells already collected instead of discarding the whole chapter.
        val partialTable = tableBuilder ?: return
        val table = partialTable.finish()
        val style = tableStyle
        if (table != null && style != null) output.addTable(table, style)
        tableBuilder = null
        tableStyle = null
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
        output: EpubTextBlocks,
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

        constructor(tag: String, attributes: EpubAttributes, parent: Frame?, skipping: Boolean) : this(
            tag, attributes.id, attributes.classes, attributes.style, parent, skipping,
        )
    }

    private class ListState(val ordered: Boolean, var next: Int, val depth: Int)
}
