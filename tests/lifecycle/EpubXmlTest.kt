package com.dsh.watchreader.epub

import java.io.StringReader
import org.junit.Assert.assertFalse
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

class EpubXmlTest {
    @Test
    fun entityDeclarationsAreNeverExpandedIntoChapterText() {
        val xml = """<?xml version="1.0"?>
            <!DOCTYPE html [<!ENTITY boom "EXPANDED">]>
            <html><body>&boom;</body></html>
        """.trimIndent()
        val parser = EpubXml.parser()
        val text = StringBuilder()
        try {
            parser.setInput(StringReader(xml))
            while (true) {
                val event = parser.next()
                if (event == XmlPullParser.END_DOCUMENT) break
                if (event == XmlPullParser.TEXT || event == XmlPullParser.ENTITY_REF) {
                    text.append(parser.text.orEmpty())
                }
            }
        } catch (_: Exception) {
            // Unresolved entity references are an acceptable safe outcome.
        }
        assertFalse(text.contains("EXPANDED"))
    }
}
