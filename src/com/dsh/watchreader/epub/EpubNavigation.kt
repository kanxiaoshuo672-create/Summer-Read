package com.dsh.watchreader.epub

import java.io.InputStream
import org.xmlpull.v1.XmlPullParser

/**
 * Parses optional EPUB navigation documents into chapter-title entries.
 *
 * Navigation failure is deliberately non-fatal at the call site: a damaged NCX/nav
 * must not make the whole book unreadable. Keeping the parser independent of
 * EpubBook makes that policy explicit and host-testable.
 */
internal object EpubNavigation {
    fun parseNcx(input: InputStream, ncxPath: String): Map<String, String> {
        val titles = LinkedHashMap<String, String>()
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        var text: String? = null
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (EpubXml.local(parser.name)) {
                    "text" -> text = EpubXml.safeText(parser)
                    "content" -> {
                        val src = parser.getAttributeValue(null, "src")
                        if (src != null && text != null) {
                            val key = EpubPathResolver.resolve(EpubPathResolver.directory(ncxPath), src)
                            if (key !in titles) titles[key] = text.trimAscii()
                        }
                    }
                }
            }
            event = parser.next()
        }
        return titles
    }

    fun parseNav(input: InputStream, navPath: String): Map<String, String> {
        val titles = LinkedHashMap<String, String>()
        val parser = EpubXml.parser()
        parser.setInput(input, null)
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
                val key = EpubPathResolver.resolve(EpubPathResolver.directory(navPath), href)
                val text = buffer.toString().trimAscii()
                if (text.isNotEmpty() && key !in titles) titles[key] = text
                href = null
            }
            event = parser.next()
        }
        return titles
    }
}
