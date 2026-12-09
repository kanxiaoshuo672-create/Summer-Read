package com.dsh.watchreader.epub

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Shared parser configuration and EPUB XML name helpers.
 * Uses the platform XmlPullParserFactory so the same code path runs on device and host JVM.
 */
internal object EpubXml {
    fun parser(): XmlPullParser {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        } catch (_: Exception) {
        }
        return parser
    }

    fun local(name: String): String = name.substringAfterLast(':')

    fun safeText(parser: XmlPullParser): String? = try {
        parser.nextText()
    } catch (_: Exception) {
        null
    }
}
