package com.dsh.watchreader.epub

/**
 * EPUB XHTML 的最小 DOM 节点。
 *
 * 只保存结构、属性和文本；CSS 级联与内容转块分别由 EpubStyleResolver 和
 * EpubContentParser 处理，因此该树可以在 host JVM 测试。
 */
internal class EpubHtmlNode(val tag: String, val parent: EpubHtmlNode?) {
    val attrs = hashMapOf<String, String>()
    val children = mutableListOf<Any>()

    fun attr(name: String): String = attrs[name].orEmpty()
}
