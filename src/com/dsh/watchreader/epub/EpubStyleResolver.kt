package com.dsh.watchreader.epub

/**
 * EPUB CSS 级联：选择器匹配、特异性、!important、继承与内联样式。
 *
 * 纯逻辑，不依赖 Android 或归档 I/O；EpubContentParser 只负责把结果应用到块上。
 */
internal object EpubStyleResolver {
    private class Winner(val declaration: CssDeclaration, val specificity: Int)

    fun computed(
        node: EpubHtmlNode,
        parent: Map<String, String?>,
        rules: List<CssRule>,
    ): Map<String, String?> {
        val winners = hashMapOf<String, Winner>()
        // Semantic HTML defaults are weaker than all author rules.
        if (node.tag == "b" || node.tag == "strong" || headingLevel(node.tag) > 0) {
            offer(winners, CssDeclaration("font-weight", "bold", false), -1)
        }
        if (node.tag == "i" || node.tag == "em") {
            offer(winners, CssDeclaration("font-style", "italic", false), -1)
        }
        for (rule in rules) {
            if (matches(rule, node)) {
                for (declaration in rule.declarations) offer(winners, declaration, rule.specificity)
            }
        }
        for (declaration in EpubCssParser.declarations(node.attr("style"))) {
            offer(winners, declaration, 1000000)
        }
        val style = hashMapOf<String, String?>()
        for (property in EpubCssParser.PROPERTIES) {
            val ancestor = if (property in parent) parent[property] else initial(property)
            val winner = winners[property]
            var value = winner?.declaration?.value ?: if (inherited(property)) ancestor else initial(property)
            // Missing paragraph hints preserve ReaderView's user defaults. Explicit initial still resets them.
            if (winner == null && (property == "text-align" || property == "text-indent")) {
                value = parent[property]
            }
            if (value == "inherit" || (value == "unset" && inherited(property))) value = ancestor
            if (value == "initial" || value == "unset") value = initial(property)
            if (property == "font-weight") {
                val weight = ancestor?.toInt() ?: 400
                value = when (value) {
                    null, "normal" -> "400"
                    "bold" -> "700"
                    "bolder" -> when {
                        weight < 350 -> "400"
                        weight < 550 -> "700"
                        else -> "900"
                    }
                    "lighter" -> when {
                        weight < 550 -> "100"
                        weight < 750 -> "400"
                        else -> "700"
                    }
                    else -> value
                }
            }
            style[property] = value
        }
        return style
    }

    fun headingLevel(tag: String): Int =
        if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') tag[1] - '0' else 0

    private fun initial(property: String): String = when (property) {
        "font-weight" -> "400"
        "font-style" -> "normal"
        "text-align" -> "start"
        else -> "0"
    }

    private fun inherited(property: String): Boolean = when (property) {
        "font-weight", "font-style", "text-align", "text-indent" -> true
        else -> false
    }

    private fun simpleMatches(selector: String, node: EpubHtmlNode): Boolean {
        var pos = 0
        while (pos < selector.length && selector[pos] != '.' && selector[pos] != '#') pos++
        val tag = selector.substring(0, pos)
        if (tag.isNotEmpty() && tag != "*" && !tag.equals(node.tag, ignoreCase = true)) return false
        while (pos < selector.length) {
            val kind = selector[pos++]
            val start = pos
            while (pos < selector.length && selector[pos] != '.' && selector[pos] != '#') pos++
            val name = selector.substring(start, pos)
            if (kind == '#') {
                if (name != node.attr("id")) return false
            } else if (!EpubCssParser.hasWord(node.attr("class"), name)) {
                return false
            }
        }
        return true
    }

    private fun matches(rule: CssRule, element: EpubHtmlNode): Boolean {
        var index = rule.selector.lastIndex
        if (!simpleMatches(rule.selector[index--], element)) return false
        var node = element.parent
        while (index >= 0) {
            while (node != null && !simpleMatches(rule.selector[index], node)) node = node.parent
            if (node == null) return false
            index--
            node = node.parent
        }
        return true
    }

    private fun offer(winners: MutableMap<String, Winner>, declaration: CssDeclaration, specificity: Int) {
        val old = winners[declaration.property]
        if (old == null || (declaration.important && !old.declaration.important) ||
            (declaration.important == old.declaration.important && specificity >= old.specificity)
        ) {
            winners[declaration.property] = Winner(declaration, specificity)
        }
    }
}
