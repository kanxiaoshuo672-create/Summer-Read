package com.dsh.watchreader.epub

import com.dsh.watchreader.data.Limits
import java.io.InputStream
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

/**
 * Parses optional EPUB navigation documents into chapter-title entries.
 *
 * Navigation failure is deliberately non-fatal at the call site: a damaged NCX/nav
 * must not make the whole book unreadable. Keeping the parser independent of
 * EpubBook makes that policy explicit and host-testable.
 *
 * nav 文档里除了 toc 还可能有 landmarks / page-list；只取 toc（没有 type 时退回
 * 第一个 nav），避免把“封面”“版权页”当成章节标题。
 */
internal data class EpubNavEntry(
    val reference: EpubReference,
    val title: String,
)

internal object EpubNavigation {
    fun parseNcx(input: InputStream, ncxPath: String): Map<String, String> =
        firstTitleByPath(parseNcxEntries(input, ncxPath))

    fun parseNcxEntries(input: InputStream, ncxPath: String): List<EpubNavEntry> {
        val entries = ArrayList<EpubNavEntry>()
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        var text: String? = null
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (EpubXml.local(parser.name)) {
                    "navPoint" -> text = null
                    "text" -> text = EpubXml.safeText(parser)
                    "content" -> {
                        val src = parser.getAttributeValue(null, "src")
                        val label = text
                        if (src != null && !label.isNullOrEmpty()) {
                            val reference = EpubPathResolver.resolveReference(EpubPathResolver.directory(ncxPath), src)
                            if (reference.path.isNotEmpty()) {
                                entries.add(
                                    EpubNavEntry(
                                        reference,
                                        label.trimAscii().take(Limits.MAX_READING_CHAPTER_TITLE),
                                    ),
                                )
                            }
                        }
                        text = null
                    }
                }
            }
            event = parser.next()
        }
        return entries
    }

    private class NavEntry(
        val reference: EpubReference,
        val title: String,
        val toc: Boolean,
        val untyped: Boolean,
        val navIndex: Int,
    )

    fun parseNav(input: InputStream, navPath: String): Map<String, String> =
        firstTitleByPath(parseNavEntries(input, navPath))

    fun parseNavEntries(input: InputStream, navPath: String): List<EpubNavEntry> {
        val entries = ArrayList<NavEntry>()
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        var href: String? = null
        val buffer = StringBuilder()
        var navDepth = 0
        var navIndex = 0
        var currentToc = false
        var currentUntyped = false
        var currentNavIndex = -1
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && EpubXml.local(parser.name) == "nav") {
                navDepth++
                navIndex++
                currentNavIndex = navIndex
                val type = attribute(parser, "type")
                currentToc = EpubCssParser.hasWord(type.lowercase(Locale.ROOT), "toc")
                currentUntyped = type.isBlank()
            } else if (event == XmlPullParser.END_TAG && EpubXml.local(parser.name) == "nav") {
                if (navDepth > 0) navDepth--
                if (navDepth == 0) {
                    currentToc = false
                    currentUntyped = false
                    currentNavIndex = -1
                }
            } else if (event == XmlPullParser.START_TAG && EpubXml.local(parser.name) == "a") {
                href = parser.getAttributeValue(null, "href")
                buffer.setLength(0)
            } else if (event == XmlPullParser.TEXT && href != null) {
                buffer.append(parser.text)
            } else if (event == XmlPullParser.END_TAG && EpubXml.local(parser.name) == "a" && href != null) {
                val reference = EpubPathResolver.resolveReference(EpubPathResolver.directory(navPath), href)
                val text = buffer.toString().trimAscii()
                if (reference.path.isNotEmpty() && text.isNotEmpty()) {
                    entries.add(NavEntry(reference, text, currentToc, currentUntyped, currentNavIndex))
                }
                href = null
            }
            event = parser.next()
        }

        // 优先级：显式 toc > 无 type 的第一个 nav > 不在 nav 里的旧式链接。
        val firstUntypedNav = entries.firstOrNull { it.untyped }?.navIndex ?: Int.MIN_VALUE
        val pool = entries.filter { it.toc }.ifEmpty {
            entries.filter { it.untyped && it.navIndex == firstUntypedNav }
        }.ifEmpty {
            entries.filter { it.navIndex < 0 }
        }
        return pool.map {
            EpubNavEntry(it.reference, it.title.take(Limits.MAX_READING_CHAPTER_TITLE))
        }
    }

    private fun firstTitleByPath(entries: List<EpubNavEntry>): Map<String, String> {
        val titles = LinkedHashMap<String, String>()
        for (entry in entries) {
            if (entry.reference.path !in titles) titles[entry.reference.path] = entry.title
        }
        return titles
    }

    private fun attribute(parser: XmlPullParser, name: String): String {
        for (index in 0 until parser.attributeCount) {
            if (EpubXml.local(parser.getAttributeName(index)).equals(name, ignoreCase = true)) {
                return parser.getAttributeValue(index).orEmpty()
            }
        }
        return ""
    }
}
