package com.dsh.watchreader.epub

import com.dsh.watchreader.Chapter
import com.dsh.watchreader.diagnostics.AppLog
import java.io.InputStream
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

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
        val output = EpubTextBlocks(chapter)
        open()?.use { EpubChapterWalker(cascade, output, baseDir, checkCancelled).render(it) }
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
        val attributes = EpubAttributes()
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
}
