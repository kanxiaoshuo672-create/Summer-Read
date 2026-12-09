package com.dsh.watchreader

import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.StyleSpan
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Locale
import java.util.regex.Pattern
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.epub.EpubArchive
import com.dsh.watchreader.epub.EpubCssCache
import com.dsh.watchreader.epub.CssDeclaration
import com.dsh.watchreader.epub.CssRule
import com.dsh.watchreader.epub.EpubCssParser
import com.dsh.watchreader.epub.EpubXml
import com.dsh.watchreader.epub.trimAscii
import com.dsh.watchreader.epub.EpubPathResolver

/** EPUB2/3：container → OPF → spine/NCX/nav → XHTML 转块。 */
open class EpubBook @Throws(IOException::class) constructor(private val file: File) : Book {
    private class SpineItem(val href: String) {
        var title: String? = null
        var size = 0
        var bytesBefore = 0
    }

    private class ManifestItem(val href: String, val mediaType: String, val properties: String)

    private val archive = EpubArchive(file)
    private val closed = AtomicBoolean(false)
    private val spine = mutableListOf<SpineItem>()
    private val manifest = linkedMapOf<String, ManifestItem>()
    private val tocTitles = hashMapOf<String, String>()
    private var title = stripExtension(file.name)
    private var author = ""
    private var coverPath: String? = null
    private var spineTocId: String? = null
    private var totalWeight = 0
    private var cachedIndex = -1
    private var cached: Chapter? = null
    internal fun imagePixelBudget(imageCount: Int): Int =
        minOf(MAX_IMAGE_PIXELS, maxOf(MIN_IMAGE_PIXELS, CHAPTER_IMAGE_PIXELS / imageCount.coerceAtLeast(1)))
    private val cssCache = EpubCssCache<String, CachedCss>(
        CSS_CACHE_MAX_ENTRIES, CSS_CACHE_MAX_BYTES, CSS_CACHE_MAX_RULES, CSS_CACHE_SHEET_MAX_BYTES,
        CachedCss::bytes, { it.rules.size },
    )

    init {
        try {
            if (archive.has("META-INF/encryption.xml")) {
                throw IOException("这本 EPUB 有 DRM，暂不支持")
            }

            val opfPath = findOpfPath()
            if (opfPath == null) throw IOException("不是有效的 EPUB：缺 OPF")
            parseOpf(opfPath, EpubPathResolver.directory(opfPath))
            parseToc()
            loadWeights()
            if (spine.isEmpty()) throw IOException("这本 EPUB 没有正文")
        } catch (error: Throwable) {
            // 构造阶段任何失败都必须关闭已经打开的 ZipFile，否则书架扫描会长期占用文件句柄。
            close()
            throw error
        }
    }

    private fun findOpfPath(): String? {
        if (!archive.has("META-INF/container.xml")) return null
        val bytes = archive.read("META-INF/container.xml") ?: return null
        val parser = EpubXml.parser()
        try {
            parser.setInput(java.io.ByteArrayInputStream(bytes), null)
            while (true) {
                when (parser.next()) {
                    XmlPullParser.END_DOCUMENT -> return null
                    XmlPullParser.START_TAG -> if (EpubXml.local(parser.name) == "rootfile") {
                        val path = parser.getAttributeValue(null, "full-path")
                        if (!path.isNullOrEmpty()) return path
                    }
                }
            }
        } catch (_: Exception) {
            throw IOException("container.xml 解析失败")
        }
    }

    private fun parseOpf(opfPath: String, opfDir: String) {
        val bytes = archive.read(opfPath) ?: throw IOException("OPF 不存在")
        val parser = EpubXml.parser()
        var coverId: String? = null
        var spineToc: String? = null
        val spineIds = mutableListOf<String>()
        try {
            parser.setInput(java.io.ByteArrayInputStream(bytes), null)
            var event = parser.next()
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (EpubXml.local(parser.name)) {
                        "item" -> {
                            val id = parser.getAttributeValue(null, "id")
                            val href = parser.getAttributeValue(null, "href")
                            val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                            val properties = parser.getAttributeValue(null, "properties").orEmpty()
                            if (id != null && href != null) {
                                manifest[id] = ManifestItem(EpubPathResolver.resolve(opfDir, href), mediaType, properties)
                            }
                        }
                        "spine" -> spineToc = parser.getAttributeValue(null, "toc")
                        "itemref" -> {
                            val id = parser.getAttributeValue(null, "idref")
                            if (id != null) spineIds.add(id)
                        }
                        "meta" -> {
                            val name = parser.getAttributeValue(null, "name")
                            val content = parser.getAttributeValue(null, "content")
                            if (name == "cover" && content != null) coverId = content
                        }
                        "title" -> {
                            val text = EpubXml.safeText(parser)?.trimAscii()
                            if (!text.isNullOrEmpty()) title = text
                        }
                        "creator" -> {
                            val text = EpubXml.safeText(parser)
                            if (text != null) author = text.trimAscii()
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            throw IOException("OPF 解析失败")
        }

        for (id in spineIds) {
            val item = manifest[id] ?: continue
            spine.add(SpineItem(item.href))
        }

        coverPath = coverId?.let { manifest[it]?.href }
            ?: manifest.values.firstOrNull { "cover-image" in it.properties }?.href
        spineTocId = spineToc
    }

    private fun parseToc() {
        val ncxPath = spineTocId?.let { manifest[it]?.href }
            ?: manifest.values.firstOrNull { "dtbncx" in it.mediaType }?.href
        if (ncxPath != null) parseNcx(ncxPath)
        if (tocTitles.isEmpty()) {
            val navPath = manifest.values.firstOrNull { "nav" in it.properties }?.href
            if (navPath != null) parseNav(navPath)
        }
        for (item in spine) {
            item.title = tocTitles[item.href]?.takeIf { it.isNotEmpty() }
        }
    }

    private fun parseNcx(path: String) {
        val bytes = archive.read(path) ?: return
        try {
                val parser = EpubXml.parser()
            parser.setInput(java.io.ByteArrayInputStream(bytes), null)
            var text: String? = null
            var event = parser.next()
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (EpubXml.local(parser.name)) {
                        "text" -> text = EpubXml.safeText(parser)
                        "content" -> {
                            val src = parser.getAttributeValue(null, "src")
                            if (src != null && text != null) {
                                val key = EpubPathResolver.resolve(EpubPathResolver.directory(path), src)
                                if (key !in tocTitles) tocTitles[key] = text.trimAscii()
                            }
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
        }
    }

    private fun parseNav(path: String) {
        val bytes = archive.read(path) ?: return
        try {
                val parser = EpubXml.parser()
            parser.setInput(java.io.ByteArrayInputStream(bytes), null)
            var href: String? = null
            val buffer = StringBuilder()
            var event = parser.next()
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && EpubXml.local(parser.name) == "a") {
                    href = parser.getAttributeValue(null, "href")
                    buffer.setLength(0)
                } else if (event == XmlPullParser.TEXT && href != null) {
                    buffer.append(parser.text)
                } else if (event == XmlPullParser.END_TAG && EpubXml.local(parser.name) == "a" && href != null) {
                    val key = EpubPathResolver.resolve(EpubPathResolver.directory(path), href)
                    val text = buffer.toString().trimAscii()
                    if (text.isNotEmpty() && key !in tocTitles) tocTitles[key] = text
                    href = null
                }
                event = parser.next()
            }
        } catch (_: Exception) {
        }
    }

    private fun loadWeights() {
        var accumulated = 0
        for (item in spine) {
            val size = archive.size(item.href)
            item.size = if (size > 0) size.toInt() else 4000
            item.bytesBefore = accumulated
            accumulated += item.size
        }
        totalWeight = maxOf(1, accumulated)
    }

    override fun title(): String = title

    override fun author(): String = author

    override fun format(): String = "EPUB"

    override fun file(): File = file

    override fun chapterCount(): Int = spine.size

    internal fun chapterResourceExists(index: Int): Boolean =
        spine.getOrNull(index.coerceIn(0, spine.lastIndex))?.href?.let(archive::has) == true

    override fun chapterTitle(index: Int): String {
        val clamped = maxOf(0, minOf(index, spine.size - 1))
        return spine[clamped].title ?: "第 ${clamped + 1} 节"
    }

    override fun chapter(index: Int): Chapter {
        val clamped = maxOf(0, minOf(index, chapterCount() - 1))
        if (clamped == cachedIndex) cached?.let { return it }
        val chapter = Chapter()
        chapter.title = chapterTitle(clamped)
        val item = spine[clamped]
        chapter.weight = item.size
        if (archive.has(item.href)) {
            try {
                // Stream the spine document: a single huge XHTML must not be copied onto the heap.
                archive.openStream(item.href)?.use { parseXhtml(it, EpubPathResolver.directory(item.href), chapter) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                checkChapterInterrupted()
                AppLog.w("EpubBook", "chapter parse failed index=$clamped ${AppLog.errorClass(error)}")
            }
        }
        checkChapterInterrupted()
        cachedIndex = clamped
        cached = chapter
        return chapter
    }

    /** Small DOM: stylesheets can occur after the text they affect. */
    private class HtmlNode(val tag: String, val parent: HtmlNode?) {
        val attrs = hashMapOf<String, String>()
        val children = mutableListOf<Any>()

        fun attr(name: String): String = attrs[name].orEmpty()
    }

    private class CachedCss(val rules: List<CssRule>, val bytes: Int)

    private class Winner(val declaration: CssDeclaration, val specificity: Int)

    private fun externalCss(path: String): List<CssRule> {
        cssCache[path]?.let { return it.rules }
        val bytes = archive.read(path) ?: return emptyList()
        val rules = mutableListOf<CssRule>()
        EpubCssParser.parse(String(bytes, Charsets.UTF_8), rules, ::checkChapterInterrupted)
        val size = bytes.size
        // Cache admission is bounded and never truncates source or changes cascade order.
        cssCache.putIfCacheable(path, CachedCss(rules, size), size)
        return rules
    }

    private fun parseXhtml(input: InputStream, baseDir: String, chapter: Chapter) {
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        val root = HtmlNode("", null)
        var current = root
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            checkChapterInterrupted()
            when (event) {
                XmlPullParser.START_TAG -> {
                    val node = HtmlNode(EpubXml.local(parser.name).lowercase(Locale.US), current)
                    for (index in 0 until parser.attributeCount) {
                        val name = EpubXml.local(parser.getAttributeName(index)).lowercase(Locale.US)
                        node.attrs[name] = parser.getAttributeValue(index)
                    }
                    current.children.add(node)
                    current = node
                }
                XmlPullParser.END_TAG -> current = current.parent ?: current
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    val text = parser.text
                    if (text != null) current.children.add(text)
                }
            }
            event = parser.next()
        }
        val rules = mutableListOf<CssRule>()
        collectCss(root, baseDir, rules)
        val output = TextBlocks(chapter)
        renderNode(root, emptyMap(), rules, output, null, 0, baseDir)
        output.flush()
    }

    private fun collectCss(node: HtmlNode, baseDir: String, rules: MutableList<CssRule>) {
        checkChapterInterrupted()
        if (node.tag == "style") {
            val css = StringBuilder()
            for (child in node.children) if (child is String) css.append(child)
            EpubCssParser.parse(css.toString(), rules, ::checkChapterInterrupted)
        } else if (node.tag == "link" && EpubCssParser.hasWord(node.attr("rel").lowercase(Locale.US), "stylesheet")) {
            val href = node.attr("href")
            // EPUB assets only: never fetch network stylesheets.
            if (href.isNotEmpty() && ':' !in href && !href.startsWith("//")) {
                rules.addAll(externalCss(EpubPathResolver.resolve(baseDir, href)))
            }
        }
        for (child in node.children) {
            if (child is HtmlNode) collectCss(child, baseDir, rules)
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
            if (buffer.isNotEmpty() && buffer.toString().trimAscii().isNotEmpty()) {
                val copy = SpannableStringBuilder(buffer)
                val block = if (heading > 0) Block.heading(copy, heading) else Block.text(copy)
                applyBlockStyle(block, blockStyle)
                chapter.blocks.add(block)
                chapter.chars += copy.length
            }
            buffer.clear()
            buffer.clearSpans()
        }
    }

    private fun renderNode(
        node: HtmlNode,
        parent: Map<String, String?>,
        rules: List<CssRule>,
        output: TextBlocks,
        owner: Map<String, String?>?,
        heading: Int,
        baseDir: String,
    ) {
        checkChapterInterrupted()
        val tag = node.tag
        when (tag) {
            "head", "style", "script", "title", "link", "meta" -> return
        }
        val style = computed(node, parent, rules)
        val block = blockTag(tag)
        if (block) output.flush()
        val blockOwner = if (block) style else owner
        val blockHeading = if (block) headingLevel(tag) else heading
        when (tag) {
            "br" -> output.append("\n", style, blockOwner, blockHeading)
            "hr", "img" -> {
                output.flush()
                if (tag == "hr") {
                    val line = Block.hr()
                    applyBlockStyle(line, style)
                    output.chapter.blocks.add(line)
                } else {
                    val src = node.attr("src")
                    if (src.isNotEmpty() && ':' !in src && !src.startsWith("//")) {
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
                    renderNode(child as HtmlNode, style, rules, output, blockOwner, blockHeading, baseDir)
                }
            }
        }
        if (block) output.flush()
    }

    override fun image(path: String?, targetWidth: Int): Bitmap? {
        return image(path ?: return null, targetWidth, Int.MAX_VALUE)
    }

    internal fun image(path: String, targetWidth: Int, targetHeight: Int, maxPixels: Int = MAX_IMAGE_PIXELS): Bitmap? =
        try { archive.decodeImage(path, targetWidth, targetHeight, maxPixels) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }

    override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int): Int {
        if (totalWeight <= 0) return 0
        val index = maxOf(0, minOf(chapterIndex, spine.size - 1))
        val item = spine[index]
        val ratio = if (chapterChars > 0) minOf(1f, charOffset / chapterChars.toFloat()) else 0f
        val position = item.bytesBefore + (item.size * ratio).toLong()
        return minOf(100L, position * 100L / totalWeight).toInt()
    }

    @Volatile
    private var characterCount = -1L

    override fun charCount(): Long {
        var count = characterCount
        if (count >= 0) return count
        count = 0
        for (item in spine) {
            checkChapterInterrupted()
            val input = if (archive.has(item.href)) archive.openStream(item.href) else null
            if (input != null) {
                input.use { count += countVisibleText(it) }
            }
        }
        characterCount = count
        return count
    }

    /** 流式统计 XHTML 正文字符：跳过标签、head/style/script 与空白，实体按 1 字计。 */
    private fun countVisibleText(input: InputStream): Long {
        val reader = input.reader(Charsets.UTF_8).buffered(8192)
        val buffer = CharArray(8192)
        val tag = StringBuilder(12)
        var count = 0L
        var inTag = false
        var closing = false
        var skipping = false
        var inEntity = false
        var entityChars = 0
        while (true) {
            checkChapterInterrupted()
            val read = reader.read(buffer)
            if (read <= 0) break
            for (i in 0 until read) {
                val ch = buffer[i]
                if (inTag) {
                    when {
                        ch == '>' -> {
                            val name = tag.toString().lowercase(Locale.ROOT)
                            if (closing) {
                                if (skipping && (name == "style" || name == "script" || name == "head")) skipping = false
                            } else if (name == "style" || name == "script" || name == "head") {
                                skipping = true
                            }
                            inTag = false
                            closing = false
                            tag.setLength(0)
                        }
                        ch == '/' && tag.isEmpty() -> closing = true
                        ch.isLetterOrDigit() && tag.length < 12 -> tag.append(ch)
                    }
                    continue
                }
                if (skipping) {
                    if (ch == '<') {
                        inTag = true
                        closing = false
                        tag.setLength(0)
                    }
                    continue
                }
                when {
                    ch == '<' -> {
                        inTag = true
                        closing = false
                        tag.setLength(0)
                    }
                    ch == '&' -> {
                        inEntity = true
                        entityChars = 0
                    }
                    inEntity -> {
                        entityChars++
                        if (ch == ';') {
                            inEntity = false
                            count++
                        } else if (ch.isWhitespace() || entityChars > 10) {
                            inEntity = false
                        }
                    }
                    !ch.isWhitespace() -> count++
                }
            }
        }
        return count
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            archive.close()
        } catch (error: Exception) {
            // 释放失败必须可诊断；关闭仍视为完成，避免重复 close 卡住清理链。
            AppLog.w("EpubBook", "archive close failed ${AppLog.errorClass(error)}")
        } finally {
            cached = null
            cachedIndex = -1
            cssCache.clear()
        }
    }

    private companion object {
        // Admission limits bound source-byte equivalents and rule counts; larger sheets parse in full.
        const val MAX_IMAGE_PIXELS = 512 * 1024
        const val CHAPTER_IMAGE_PIXELS = 2 * 1024 * 1024
        const val MIN_IMAGE_PIXELS = 4096

        fun checkChapterInterrupted() {
            if (Thread.currentThread().isInterrupted) throw CancellationException("EPUB read cancelled")
        }
        const val CSS_CACHE_MAX_ENTRIES = 8
        const val CSS_CACHE_MAX_BYTES = 256 * 1024
        const val CSS_CACHE_MAX_RULES = 2048
        const val CSS_CACHE_SHEET_MAX_BYTES = 64 * 1024
        val HTML_SPACE = Pattern.compile("[\\t\\n\\r\\f ]+")

        fun stripExtension(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }



        fun initial(property: String): String = when (property) {
            "font-weight" -> "400"
            "font-style" -> "normal"
            "text-align" -> "start"
            else -> "0"
        }

        fun simpleMatches(selector: String, node: HtmlNode): Boolean {
            var pos = 0
            while (pos < selector.length && selector[pos] != '.' && selector[pos] != '#') pos++
            val tag = selector.substring(0, pos)
            if (tag.isNotEmpty() && tag != "*" && !tag.equals(node.tag, ignoreCase = true)) return false
            while (pos < selector.length) {
                val kind = selector[pos++]
                val start = pos
                while (pos < selector.length && selector[pos] != '.' && selector[pos] != '#') pos++
                val name = selector.substring(start, pos)
                if (kind == '#') {
                    if (name != node.attr("id")) return false
                } else if (!EpubCssParser.hasWord(node.attr("class"), name)) {
                    return false
                }
            }
            return true
        }

        fun matches(rule: CssRule, element: HtmlNode): Boolean {
            var index = rule.selector.lastIndex
            if (!simpleMatches(rule.selector[index--], element)) return false
            var node = element.parent
            while (index >= 0) {
                while (node != null && !simpleMatches(rule.selector[index], node)) node = node.parent
                if (node == null) return false
                index--
                node = node.parent
            }
            return true
        }

        fun inherited(property: String): Boolean = when (property) {
            "font-weight", "font-style", "text-align", "text-indent" -> true
            else -> false
        }

        fun offer(winners: MutableMap<String, Winner>, declaration: CssDeclaration, specificity: Int) {
            val old = winners[declaration.property]
            if (old == null || (declaration.important && !old.declaration.important) ||
                (declaration.important == old.declaration.important && specificity >= old.specificity)
            ) {
                winners[declaration.property] = Winner(declaration, specificity)
            }
        }

        fun computed(node: HtmlNode, parent: Map<String, String?>, rules: List<CssRule>): Map<String, String?> {
            val winners = hashMapOf<String, Winner>()
            // Semantic HTML defaults are weaker than all author rules.
            if (node.tag == "b" || node.tag == "strong" || headingLevel(node.tag) > 0) {
                offer(winners, CssDeclaration("font-weight", "bold", false), -1)
            }
            if (node.tag == "i" || node.tag == "em") {
                offer(winners, CssDeclaration("font-style", "italic", false), -1)
            }
            for (rule in rules) if (matches(rule, node)) {
                for (declaration in rule.declarations) offer(winners, declaration, rule.specificity)
            }
            for (declaration in EpubCssParser.declarations(node.attr("style"))) offer(winners, declaration, 1000000)
            val style = hashMapOf<String, String?>()
            for (property in EpubCssParser.PROPERTIES) {
                val ancestor = if (property in parent) parent[property] else initial(property)
                val winner = winners[property]
                var value = winner?.declaration?.value ?: if (inherited(property)) ancestor else initial(property)
                // Missing paragraph hints preserve ReaderView's user defaults. Explicit initial still resets them.
                if (winner == null && (property == "text-align" || property == "text-indent")) {
                    value = parent[property]
                }
                if (value == "inherit" || (value == "unset" && inherited(property))) value = ancestor
                if (value == "initial" || value == "unset") value = initial(property)
                if (property == "font-weight") {
                    val weight = ancestor?.toInt() ?: 400
                    value = when (value) {
                        null, "normal" -> "400"
                        "bold" -> "700"
                        "bolder" -> when {
                            weight < 350 -> "400"
                            weight < 550 -> "700"
                            else -> "900"
                        }
                        "lighter" -> when {
                            weight < 550 -> "100"
                            weight < 750 -> "400"
                            else -> "700"
                        }
                        else -> value
                    }
                }
                style[property] = value
            }
            return style
        }

        fun headingLevel(tag: String): Int =
            if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') tag[1] - '0' else 0

        fun blockTag(tag: String): Boolean = headingLevel(tag) > 0 ||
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
