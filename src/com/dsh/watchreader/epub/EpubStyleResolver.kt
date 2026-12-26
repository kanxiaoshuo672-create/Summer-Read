package com.dsh.watchreader.epub

/**
 * 级联输入的最小视图：DOM 节点和流式渲染帧都实现它，选择器匹配不依赖 EpubHtmlNode。
 */
internal interface MatchTarget {
    val tag: String
    val elementId: String
    val classList: String
    val inlineStyle: String
    val parentTarget: MatchTarget?
}

/**
 * 定长的计算样式：8 个属性用槽位索引，避免每个元素新建两个 HashMap。
 * 结果不可变，子元素只读父样式。
 */
internal class ComputedStyle internal constructor(private val values: Array<String?>) {
    operator fun get(property: String): String? {
        val slot = indexOf(property)
        return if (slot < 0) null else values[slot]
    }

    internal fun value(slot: Int): String? = values[slot]

    val weight: Int get() = values[SLOT_WEIGHT]?.toIntOrNull() ?: 400
    val bold: Boolean get() = weight >= 600
    val italic: Boolean get() = values[SLOT_STYLE] != "normal"
    val textAlign: String? get() = values[SLOT_ALIGN]
    val textIndent: String? get() = values[SLOT_INDENT]
    val marginLeft: String? get() = values[SLOT_MARGIN_LEFT]
    val marginRight: String? get() = values[SLOT_MARGIN_RIGHT]
    val marginTop: String? get() = values[SLOT_MARGIN_TOP]
    val marginBottom: String? get() = values[SLOT_MARGIN_BOTTOM]
    val fontSize: String? get() = values[SLOT_FONT_SIZE]
    val lineHeight: String? get() = values[SLOT_LINE_HEIGHT]
    val textDecoration: String? get() = values[SLOT_TEXT_DECORATION]
    val display: String? get() = values[SLOT_DISPLAY]
    val fontFamily: String? get() = values[SLOT_FONT_FAMILY]
    val verticalAlign: String? get() = values[SLOT_VERTICAL_ALIGN]
    val paddingLeft: String? get() = values[SLOT_PADDING_LEFT]
    val paddingRight: String? get() = values[SLOT_PADDING_RIGHT]
    val paddingTop: String? get() = values[SLOT_PADDING_TOP]
    val paddingBottom: String? get() = values[SLOT_PADDING_BOTTOM]
    val letterSpacing: String? get() = values[SLOT_LETTER_SPACING]
    val wordSpacing: String? get() = values[SLOT_WORD_SPACING]
    val whiteSpace: String? get() = values[SLOT_WHITE_SPACE]

    internal fun toMap(): Map<String, String?> {
        val map = LinkedHashMap<String, String?>(COUNT)
        for (slot in 0 until COUNT) map[EpubCssParser.PROPERTIES[slot]] = values[slot]
        return map
    }

    companion object {
        const val COUNT = 21
        const val SLOT_WEIGHT = 0
        const val SLOT_STYLE = 1
        const val SLOT_ALIGN = 2
        const val SLOT_INDENT = 3
        const val SLOT_MARGIN_LEFT = 4
        const val SLOT_MARGIN_RIGHT = 5
        const val SLOT_MARGIN_TOP = 6
        const val SLOT_MARGIN_BOTTOM = 7
        const val SLOT_FONT_SIZE = 8
        const val SLOT_LINE_HEIGHT = 9
        const val SLOT_TEXT_DECORATION = 10
        const val SLOT_DISPLAY = 11
        const val SLOT_FONT_FAMILY = 12
        const val SLOT_VERTICAL_ALIGN = 13
        const val SLOT_PADDING_LEFT = 14
        const val SLOT_PADDING_RIGHT = 15
        const val SLOT_PADDING_TOP = 16
        const val SLOT_PADDING_BOTTOM = 17
        const val SLOT_LETTER_SPACING = 18
        const val SLOT_WORD_SPACING = 19
        const val SLOT_WHITE_SPACE = 20

        fun indexOf(property: String): Int = when (property) {
            "font-weight" -> SLOT_WEIGHT
            "font-style" -> SLOT_STYLE
            "text-align" -> SLOT_ALIGN
            "text-indent" -> SLOT_INDENT
            "margin-left" -> SLOT_MARGIN_LEFT
            "margin-right" -> SLOT_MARGIN_RIGHT
            "margin-top" -> SLOT_MARGIN_TOP
            "margin-bottom" -> SLOT_MARGIN_BOTTOM
            "font-size" -> SLOT_FONT_SIZE
            "line-height" -> SLOT_LINE_HEIGHT
            "text-decoration" -> SLOT_TEXT_DECORATION
            "display" -> SLOT_DISPLAY
            "font-family" -> SLOT_FONT_FAMILY
            "vertical-align" -> SLOT_VERTICAL_ALIGN
            "padding-left" -> SLOT_PADDING_LEFT
            "padding-right" -> SLOT_PADDING_RIGHT
            "padding-top" -> SLOT_PADDING_TOP
            "padding-bottom" -> SLOT_PADDING_BOTTOM
            "letter-spacing" -> SLOT_LETTER_SPACING
            "word-spacing" -> SLOT_WORD_SPACING
            "white-space" -> SLOT_WHITE_SPACE
            else -> -1
        }

        fun initial(slot: Int): String = when (slot) {
            SLOT_WEIGHT -> "400"
            SLOT_STYLE -> "normal"
            SLOT_ALIGN -> "start"
            SLOT_FONT_SIZE -> "1em"
            SLOT_LINE_HEIGHT -> "normal"
            SLOT_TEXT_DECORATION -> "none"
            SLOT_DISPLAY -> "inline"
            SLOT_FONT_FAMILY -> ""
            SLOT_VERTICAL_ALIGN -> "baseline"
            SLOT_LETTER_SPACING -> "normal"
            SLOT_WORD_SPACING -> "normal"
            SLOT_WHITE_SPACE -> "normal"
            else -> "0"
        }

        fun inherited(slot: Int): Boolean = when (slot) {
            SLOT_WEIGHT, SLOT_STYLE, SLOT_ALIGN, SLOT_INDENT,
            SLOT_FONT_SIZE, SLOT_LINE_HEIGHT, SLOT_TEXT_DECORATION,
            SLOT_FONT_FAMILY, SLOT_LETTER_SPACING, SLOT_WORD_SPACING, SLOT_WHITE_SPACE -> true
            else -> false
        }
    }
}

/**
 * 规则索引：按最右选择器片段的 tag 分桶，匹配时只扫可能命中的规则。
 * 同一份规则表在整章内复用，构建一次。
 */
internal class CssIndex(rules: List<CssRule>) {
    internal class Entry(val rule: CssRule, val order: Int)

    private val byTag: HashMap<String, Array<Entry>>
    private val wildcard: Array<Entry>

    init {
        val tagged = HashMap<String, MutableList<Entry>>()
        val wild = ArrayList<Entry>()
        for (index in rules.indices) {
            val rule = rules[index]
            val entry = Entry(rule, index)
            val tag = rule.parts.last().tag
            if (tag.isEmpty()) wild.add(entry) else tagged.getOrPut(tag) { ArrayList(2) }.add(entry)
        }
        byTag = HashMap(tagged.size)
        for ((tag, list) in tagged) byTag[tag] = list.toTypedArray()
        wildcard = wild.toTypedArray()
    }

    fun matching(tag: String): Array<Entry>? = byTag[tag]

    fun wildcard(): Array<Entry> = wildcard
}

/**
 * 一次级联计算：复用临时数组，不随元素数量产生额外分配。
 * 实例只属于单次解析，不可跨线程共享。
 */
internal class Cascade(private val index: CssIndex) {
    private val winners = arrayOfNulls<CssDeclaration>(ComputedStyle.COUNT)
    private val specificities = IntArray(ComputedStyle.COUNT)
    private val orders = IntArray(ComputedStyle.COUNT)

    fun compute(node: MatchTarget, parent: ComputedStyle?): ComputedStyle {
        java.util.Arrays.fill(winners, null)
        val heading = EpubStyleResolver.headingLevel(node.tag)
        if (node.tag == "b" || node.tag == "strong" || heading > 0) offer(BOLD_WEIGHT, -1, -1)
        if (node.tag == "i" || node.tag == "em") offer(ITALIC, -1, -1)
        val tagged = index.matching(node.tag)
        if (tagged != null) {
            for (entry in tagged) if (matches(entry.rule, node)) offer(entry.rule, entry.order)
        }
        for (entry in index.wildcard()) if (matches(entry.rule, node)) offer(entry.rule, entry.order)
        if (node.inlineStyle.isNotEmpty()) {
            for (declaration in EpubCssParser.declarations(node.inlineStyle)) {
                offer(declaration, 1_000_000, Int.MAX_VALUE)
            }
        }
        val values = arrayOfNulls<String>(ComputedStyle.COUNT)
        for (slot in 0 until ComputedStyle.COUNT) values[slot] = resolve(slot, parent)
        return ComputedStyle(values)
    }

    private fun offer(rule: CssRule, order: Int) {
        for (declaration in rule.declarations) offer(declaration, rule.specificity, order)
    }

    private fun offer(declaration: CssDeclaration, specificity: Int, order: Int) {
        val slot = declaration.slot
        if (slot < 0) return
        val old = winners[slot]
        if (old == null || (declaration.important && !old.important) ||
            (declaration.important == old.important &&
                (specificity > specificities[slot] ||
                    (specificity == specificities[slot] && order >= orders[slot])))
        ) {
            winners[slot] = declaration
            specificities[slot] = specificity
            orders[slot] = order
        }
    }

    private fun resolve(slot: Int, parent: ComputedStyle?): String? {
        val ancestor = parent?.value(slot) ?: ComputedStyle.initial(slot)
        val winner = winners[slot]
        var value: String? = winner?.value
            ?: if (ComputedStyle.inherited(slot)) ancestor else ComputedStyle.initial(slot)
        // Missing paragraph hints preserve ReaderView's user defaults. Explicit initial still resets them.
        if (winner == null && (slot == ComputedStyle.SLOT_ALIGN || slot == ComputedStyle.SLOT_INDENT)) {
            value = parent?.value(slot)
        }
        if (value == "inherit" || (value == "unset" && ComputedStyle.inherited(slot))) value = ancestor
        if (value == "initial" || value == "unset") value = ComputedStyle.initial(slot)
        return if (slot == ComputedStyle.SLOT_WEIGHT) resolveWeight(value, ancestor) else value
    }

    private fun resolveWeight(value: String?, ancestor: String?): String {
        val inheritedWeight = ancestor?.toIntOrNull() ?: 400
        return when (value) {
            null, "normal" -> "400"
            "bold" -> "700"
            "bolder" -> when {
                inheritedWeight < 350 -> "400"
                inheritedWeight < 550 -> "700"
                else -> "900"
            }
            "lighter" -> when {
                inheritedWeight < 550 -> "100"
                inheritedWeight < 750 -> "400"
                else -> "700"
            }
            else -> value
        }
    }

    private fun matches(rule: CssRule, node: MatchTarget): Boolean {
        val parts = rule.parts
        var index = parts.lastIndex
        if (!matchesPart(parts[index], node)) return false
        var current = node.parentTarget
        index--
        while (index >= 0) {
            while (current != null && !matchesPart(parts[index], current)) current = current.parentTarget
            if (current == null) return false
            index--
            current = current.parentTarget
        }
        return true
    }

    private fun matchesPart(part: SelectorPart, target: MatchTarget): Boolean {
        if (part.tag.isNotEmpty() && part.tag != target.tag) return false
        val id = part.id
        if (id != null && id != target.elementId) return false
        if (part.classes.isNotEmpty()) {
            val tokens = target.classList
            for (name in part.classes) if (!EpubCssParser.hasWord(tokens, name)) return false
        }
        return true
    }

    private companion object {
        // Semantic HTML defaults are weaker than all author rules.
        val BOLD_WEIGHT = CssDeclaration("font-weight", "bold", false)
        val ITALIC = CssDeclaration("font-style", "italic", false)
    }
}

/**
 * EPUB CSS 级联：选择器匹配、特异性、!important、继承与内联样式。
 *
 * 纯逻辑，不依赖 Android 或归档 I/O；EpubContentParser 只负责把结果应用到块上。
 */
internal object EpubStyleResolver {
    /**
     * 兼容入口：接受 Map 形式的父样式并返回 Map，供既有测试与旧调用点使用。
     * 生产路径走 [Cascade]，不再分配 Map。
     */
    fun computed(
        node: EpubHtmlNode,
        parent: Map<String, String?>,
        rules: List<CssRule>,
    ): Map<String, String?> = Cascade(CssIndex(rules)).compute(node, styleOf(parent)).toMap()

    fun computedStyle(node: MatchTarget, parent: ComputedStyle?, rules: List<CssRule>): ComputedStyle =
        Cascade(CssIndex(rules)).compute(node, parent)

    fun headingLevel(tag: String): Int =
        if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') tag[1] - '0' else 0

    private fun styleOf(values: Map<String, String?>): ComputedStyle {
        val slots = arrayOfNulls<String>(ComputedStyle.COUNT)
        for (slot in 0 until ComputedStyle.COUNT) {
            slots[slot] = values[EpubCssParser.PROPERTIES[slot]] ?: ComputedStyle.initial(slot)
        }
        return ComputedStyle(slots)
    }
}
