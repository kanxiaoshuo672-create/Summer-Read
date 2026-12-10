package com.dsh.watchreader.epub

/**
 * EPUB XHTML 的最小 DOM 节点。
 *
 * 只保存结构、属性和文本；CSS 级联与内容转块分别由 EpubStyleResolver 和
 * EpubContentParser 处理，因此该树可以在 host JVM 测试。
 *
 * 生产解析走流式渲染，不再构建这棵树；它保留给宿主测试与结构诊断。
 */
internal class EpubHtmlNode(override val tag: String, val parent: EpubHtmlNode?) : MatchTarget {
    val attrs = hashMapOf<String, String>()
    val children = mutableListOf<Any>()

    fun attr(name: String): String = attrs[name].orEmpty()

    override val elementId: String get() = attr("id")

    override val classList: String get() = attr("class")

    override val inlineStyle: String get() = attr("style")

    override val parentTarget: MatchTarget? get() = parent
}
