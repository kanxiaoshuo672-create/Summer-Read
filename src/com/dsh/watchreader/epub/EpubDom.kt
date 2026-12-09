package com.dsh.watchreader.epub

import java.io.InputStream
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

/**
 * 把 XHTML 流解析成 EpubHtmlNode 树。
 *
 * 解析器本身不做样式计算、不读图片、不构造 Android Spannable；这样 DOM 结构和
 * 相对路径规则可以在 host JVM 验证，内容转块仍由 EpubContentParser 负责。
 */
internal object EpubDom {
    fun parse(input: InputStream, checkCancelled: () -> Unit = {}): EpubHtmlNode {
        val parser = EpubXml.parser()
        parser.setInput(input, null)
        val root = EpubHtmlNode("", null)
        var current = root
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            checkCancelled()
            when (event) {
                XmlPullParser.START_TAG -> {
                    val node = EpubHtmlNode(EpubXml.local(parser.name).lowercase(Locale.US), current)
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
        return root
    }
}
