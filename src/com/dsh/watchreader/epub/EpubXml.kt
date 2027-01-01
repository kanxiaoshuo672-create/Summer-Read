package com.dsh.watchreader.epub

import java.util.Locale
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Shared parser configuration and EPUB XML name helpers.
 * Uses the platform XmlPullParserFactory so the same code path runs on device and host JVM.
 *
 * 工厂对象按线程复用：每章解析都 new 一个工厂会重复解析实现类，且没有收益。
 */
internal object EpubXml {
    private val factory: ThreadLocal<XmlPullParserFactory> = ThreadLocal.withInitial {
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
    }

    fun parser(): XmlPullParser {
        val parser = factory.get()!!.newPullParser()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        } catch (_: Exception) {
        }
        try {
            // XHTML/OPF never need DTD entity processing; disabling it removes the
            // entity-expansion attack surface from untrusted EPUB resources.
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (_: Exception) {
        }
        return parser
    }

    fun local(name: String): String = name.substringAfterLast(':')

    /** 去掉命名空间前缀并小写；已经小写且无前缀时直接返回原串，避免逐标签分配。 */
    fun lowerLocal(name: String): String {
        val start = name.lastIndexOf(':') + 1
        var index = start
        while (index < name.length) {
            val ch = name[index]
            if (ch in 'A'..'Z') return name.substring(start).lowercase(Locale.US)
            index++
        }
        return if (start == 0) name else name.substring(start)
    }

    fun safeText(parser: XmlPullParser): String? = try {
        parser.nextText()
    } catch (_: Exception) {
        null
    }
}
