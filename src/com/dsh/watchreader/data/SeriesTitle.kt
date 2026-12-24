package com.dsh.watchreader.data

import java.util.Locale

/**
 * 从文件名推导「系列名」，供书架与统计页把同一部作品的多个分卷自动折成合集。
 *
 * 归类标准分两步，两步都只剥文件名的尾部，剥完一定还剩非空标题：
 *
 * 1. **噪声**：发布标签括号（`【精校】`、`(epub)`）、作者后缀（`_作者：xx`、
 *    `某某著`）、完结/连载一类状态词。剥掉噪声只让名字变干净，**不构成“分卷”证据**：
 *    同一本书的不同校对版、不同格式不会因为名字变干净就被并成一个合集。
 * 2. **卷号**：`第3卷`、`卷3`、`3卷`、`第三話`、`十二冊`、`上册`、`上巻`、
 *    `Vol.3`、`Book 3`、`Part 2`、`Ep.3`、`#3`、`v03`、` 03`、`03`、
 *    `（一）`、`①`、`Ⅲ`。只有真的剥到卷号，这本书才算“分卷”，才会参与自动合并。
 *
 * 保守边界（宁可不合，不可错合）：
 * - 括号里的篇名（`（进击篇）`）既不是噪声也不是卷号，剥到它就停，外传不会并进正传；
 * - `1Q84`、`1984`、`86-不存在的战区` 这类以数字开头/结尾的真书名不会被拆；
 * - 单个 `上`/`中`/`下` 必须带分隔符才算卷号（`书 下` 算，`一人之下` 不算）；
 * - 裸中文数字（`十二`）不算卷号，它和书名里的数字无法区分；
 * - 拉丁写法（`vol.3`、`v3`、`#3`）不接受紧贴在手写单词后面的形式（`Av1` 不拆）。
 *
 * 清理后的名字一定非空；没有可剥内容时返回文件名本身。
 */
internal object SeriesTitle {
    /**
     * @property title 清理后的系列名，用于显示与分组。
     * @property stripped 是否剥掉过东西（噪声或卷号）。
     * @property volume 是否剥到过卷号；自动合并只认这一项。
     * @property index 卷号数字（1、2、10…），合集内据此从前往后排；没有卷号时为 null。
     */
    data class Candidate(
        val title: String,
        val stripped: Boolean,
        val volume: Boolean,
        val index: Int?,
    )

    private data class Peeled(val title: String, val volume: Boolean, val markers: List<String>)

    private data class Cut(val start: Int, val token: String)

    private const val MAX_ROUNDS = 8

    private const val CN_NUMBER = "零〇一二三四五六七八九十百千两廿卅壹贰叁肆伍陆柒捌玖拾佰仟"
    private const val ROMAN = "IVXLCDMivxlcdm"
    private const val ROMAN_UNICODE = "ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫⅬⅭⅮⅯ"
    private const val UNIT = "卷巻冊册部集話话章回篇編编季期"
    private const val CIRCLED = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
    private const val SINGLE_VOLUME = "上中下"

    /** `上册`、`下巻`、`前篇` 这类不跟数字的固定写法。 */
    private const val BARE_VOLUME_WORDS =
        "上卷|中卷|下卷|上冊|下冊|上册|下册|上巻|中巻|下巻|上篇|中篇|下篇|" +
            "前篇|後篇|后篇|前編|後編|前编|后编|序章|終章|终章|尾聲|尾声|完結篇|完结篇"

    private val BARE_VOLUME_SET = BARE_VOLUME_WORDS.split("|").toSet()

    /**
     * 所有“可以出现在卷号前的分隔符”的唯一来源。
     *
     * 之前 TAIL_JUNK、AUTHOR_COLON、STATUS_TAIL、SEP_TAIL 各自手抄一份字符类，
     * 漏掉中文句号 `。` 后，`书。1.epub` 这类文件名就识别不出卷号。新增或调整
     * 分隔符时只改这里，避免再出现某条规则认识、另一条不认识的分叉。
     */
    private const val SEP_CHARS = "\\s_\\-—–·・.,:;：、，。"

    private val SPACE = Regex("\\s+")
    private val TAIL_JUNK = Regex("[$SEP_CHARS]+$")
    private val NOISE_BRACKET = Regex("[（(【［\\[][^）)】］\\]]*[）)】］\\]]")
    private val AUTHOR_COLON = Regex("(?i)[$SEP_CHARS]+(?:作者|著者|原作|作|by)\\s*[:：]\\s*.*$")
    private val AUTHOR_NAME = Regex("[\\s_\\-—–·・]+\\S{1,12}著$")
    private val STATUS_TAIL = Regex(
        "(?i)[$SEP_CHARS]+" +
            "(?:全本|全集|完结|完結|连载|連載|精校|校对|校對|精排|重制|自制|epub|txt|mobi|azw3)$",
    )

    /** `第3卷`、`卷3`、`3卷`、`第三話`、`上册`。 */
    private val VOLUME_WORD_TAIL = Regex(
        "(?i)(?:第\\s*(?:[0-9]{1,4}|[$CN_NUMBER]{1,6}|[$ROMAN]{1,8})\\s*[$UNIT]" +
            "|(?:[0-9]{1,4}|[$CN_NUMBER$SINGLE_VOLUME]{1,4}|[$ROMAN]{1,8})\\s*[$UNIT]" +
            "|[$UNIT]\\s*(?:[0-9]{1,4}|[$CN_NUMBER]{1,4}|[$ROMAN]{1,8})" +
            "|$BARE_VOLUME_WORDS)$",
    )

    /** `Vol.3`、`Book 3`、`Part 2`、`Ep.3`、`#3`、`v03`。 */
    private val LATIN_TAIL = Regex(
        "(?i)(?:vol(?:ume)?\\.?|book|part|episode|ep\\.?|season|chapter|ch\\.?)\\s*[0-9]{1,4}$" +
            "|#\\s*[0-9]{1,4}$" +
            "|[vV]\\s*[0-9]{1,3}$",
    )

    /** 分隔符 + 卷号：`书 03`、`书-2`、`书·下`、`书：十二`、`书 续篇`。 */
    private val SEP_TAIL = Regex(
        "[$SEP_CHARS]+" +
            "(?:[0-9]{1,3}|[$CN_NUMBER]{1,4}|[$SINGLE_VOLUME]|前篇|後篇|后篇|前編|後編|前编|后编|续篇|續篇)$",
    )

    /** 篇名括号后面的卷号：`刀剑神域（进击篇）01`。 */
    private val CLOSE_NUMBER = Regex("[)）\\]】］]\\s*[0-9]{1,3}$")

    /** 中日文字符后紧跟的数字：`反文字的数秘术师5`、`五分钟！1`。 */
    private val CJK_NUMBER = Regex(
        "[\\u3040-\\u30FF\\u3400-\\u9FFF\\uF900-\\uFAFF！？」』】]\\s*[0-9]{1,3}$",
    )

    private val CIRCLE_TAIL = Regex("[$CIRCLED]+$")
    private val ROMAN_TAIL = Regex("[$ROMAN_UNICODE]+$")

    private val EDITION = Regex("(?i)(?:全|共)?\\s*[0-9]{1,3}\\s*[卷冊册]")

    private val TAGS = setOf(
        "epub", "txt", "mobi", "azw3", "pdf", "fb2",
        "全本", "全集", "完结", "完結", "完结版", "完結版", "连载", "連載",
        "精校", "校对", "校對", "精排", "排版", "整理", "重制", "自制",
        "插图", "插畫", "插图版", "插畫版", "插图本", "插圖本", "彩图", "彩插", "横排", "竖排",
        "简中", "繁中", "简体", "繁体", "中文", "汉化", "无删减", "未删减", "无删节", "未删节",
        "完", "全", "番外", "番外篇", "新版", "旧版", "文库", "文庫",
        "修订版", "修訂版", "完整版", "典藏版", "珍藏版",
        "副本", "复件", "拷貝", "拷贝", "copy",
    )

    private val COPY_HYPHEN = Regex("-(\\d{1,2})$")
    private val COPY_PAREN = Regex("\\s*[（(]\\d{1,2}[）)]$")
    private val COPY_WORD = Regex("(?i)[\\s_\\-]*[（(]?(?:副本|复件|拷贝|copy)[）)]?$")

    private val SEPARATOR_CHARS = " \t_-—–·・.,:;：、，。()（）[]【】"

    fun of(fileName: String): Candidate {
        val normalized = baseTitle(fileName)
        val cleaned = reduce(normalized)
        val peeled = peel(cleaned)
        val title = peeled.title.ifEmpty { normalized }
        // 从外层往内层找：`书 第3卷（上）` 取 3，`书（上）` 取 1。
        val index = peeled.markers.asReversed().firstNotNullOfOrNull { volumeNumber(it) }
        return Candidate(title, title != normalized, peeled.volume, index)
    }

    fun key(fileName: String): String = keyOf(of(fileName))

    /** 分隔符、括号全半角先统一再比较，避免只差一个 `（）` 的分卷漏合。 */
    fun keyOf(candidate: Candidate): String {
        val out = StringBuilder(candidate.title.length)
        for (ch in candidate.title.lowercase(Locale.ROOT)) {
            out.append(
                when (ch) {
                    '（' -> '('
                    '）' -> ')'
                    '【' -> '['
                    '】' -> ']'
                    '［' -> '['
                    '］' -> ']'
                    '：' -> ':'
                    else -> ch
                },
            )
        }
        return out.toString()
    }

    /**
     * 识别导入器生成的重复副本名：`书名-1.epub`（保留两份时 publishUnique 的后缀）、
     * `书名 (1).epub`（系统/网盘后缀）和 `书名（副本）.epub`。
     *
     * 这类 `-1`/`-2` 不带前导零，和卷号 `-01` 区分；统计页据此避免把同一本书的
     * 重复副本算成两个分卷。
     */
    fun duplicateBase(fileName: String): String? {
        val base = baseTitle(fileName)
        COPY_HYPHEN.find(base)?.let { match ->
            if (match.groupValues[1].startsWith("0")) return null
            return base.substring(0, match.range.first).trim().ifEmpty { null }
        }
        COPY_PAREN.find(base)?.let { match ->
            return base.substring(0, match.range.first).trim().ifEmpty { null }
        }
        COPY_WORD.find(base)?.let { match ->
            return base.substring(0, match.range.first).trim().ifEmpty { null }
        }
        return null
    }

    fun baseTitle(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        val noExt = if (dot > 0) fileName.substring(0, dot) else fileName
        return trimTail(normalize(noExt)).ifEmpty { noExt.trim() }
    }

    /** 第一步：去掉噪声（标签括号、作者后缀、状态词），逐轮剥到稳定。 */
    private fun reduce(value: String): String {
        var s = trimTail(SPACE.replace(value, " "))
        var rounds = 0
        while (rounds++ < MAX_ROUNDS) {
            val before = s
            s = NOISE_BRACKET.replace(s) { match ->
                if (isNoiseText(match.value.substring(1, match.value.length - 1))) " " else match.value
            }
            s = trimTail(SPACE.replace(s, " "))
            s = cutAuthor(s)
            s = cutStatus(s)
            if (s == before) break
        }
        return s
    }

    /** 第二步：逐轮剥卷号；剥到篇名括号或没有可剥内容就停。 */
    private fun peel(value: String): Peeled {
        var s = trimTail(value)
        val markers = ArrayList<String>(4)
        var rounds = 0
        while (rounds++ < MAX_ROUNDS) {
            val cut = tailCut(s) ?: break
            val next = trimTail(s.substring(0, cut.start))
            if (next.isEmpty()) break
            s = next
            if (cut.token.isNotEmpty()) markers.add(cut.token)
        }
        return Peeled(s, markers.isNotEmpty(), markers)
    }

    private fun tailCut(value: String): Cut? {
        if (value.isEmpty()) return null
        val bracket = bracketTail(value)
        if (bracket != null) {
            val content = value.substring(bracket + 1, value.length - 1)
            return if (isVolumeText(content)) Cut(bracket, content.trim()) else null
        }
        VOLUME_WORD_TAIL.find(value)?.let { match ->
            if (match.range.last == value.lastIndex && match.range.first > 0) {
                return Cut(match.range.first, match.value)
            }
        }
        LATIN_TAIL.find(value)?.let { match ->
            if (match.range.last == value.lastIndex && match.range.first > 0 &&
                !asciiLetterAt(value, match.range.first - 1)
            ) {
                return Cut(match.range.first, match.value)
            }
        }
        SEP_TAIL.find(value)?.let { match ->
            if (match.range.last == value.lastIndex && match.range.first > 0) {
                return Cut(match.range.first, match.value)
            }
        }
        CLOSE_NUMBER.find(value)?.let { match ->
            if (match.range.last == value.lastIndex && match.range.first > 0) {
                return Cut(match.range.first + 1, match.value.trim())
            }
        }
        CJK_NUMBER.find(value)?.let { match ->
            if (match.range.last == value.lastIndex && match.range.first > 0) {
                return Cut(match.range.first + 1, match.value.trim())
            }
        }
        CIRCLE_TAIL.find(value)?.let { match ->
            if (match.range.last == value.lastIndex && match.range.first > 0) {
                return Cut(match.range.first, match.value)
            }
        }
        ROMAN_TAIL.find(value)?.let { match ->
            if (match.range.last == value.lastIndex && match.range.first > 0) {
                return Cut(match.range.first, match.value)
            }
        }
        return null
    }

    /** 结尾括号的起始位置；没有成对括号时返回 null。 */
    private fun bracketTail(value: String): Int? {
        val last = value.lastOrNull() ?: return null
        val opens: String
        val closes: String
        if (last == ')' || last == '）') {
            opens = "(（"
            closes = ")）"
        } else if (last == ']' || last == '】' || last == '］') {
            opens = "[【［"
            closes = "]】］"
        } else {
            return null
        }
        val start = value.indexOfLast { it in opens }
        if (start < 0) return null
        val inner = value.substring(start + 1, value.length - 1)
        if (inner.any { it in opens || it in closes }) return null
        return start
    }

    /** 括号内容是否只是卷号（`（1）`、`（一）`、`（第3卷）`、`（上）`）。 */
    private fun isVolumeText(raw: String): Boolean {
        val text = trimTail(raw).trim()
        if (text.isEmpty()) return false
        val compact = text.replace(" ", "")
        if (compact.length <= 4 && compact.all { it in '0'..'9' }) return true
        if (compact.length <= 6 && compact.all { it in CN_NUMBER }) return true
        if (compact.length <= 8 && compact.all { it in ROMAN }) return true
        if (compact.length <= 8 && compact.all { it in ROMAN_UNICODE }) return true
        if (compact.length <= 2 && compact.all { it in SINGLE_VOLUME }) return true
        if (compact.length <= 2 && compact.all { it in CIRCLED }) return true
        if (compact in BARE_VOLUME_SET) return true
        if (matchesWhole(VOLUME_WORD_TAIL, compact)) return true
        return matchesWhole(LATIN_TAIL, compact)
    }

    /** 括号内容是否只是发布标签/作者，而不是篇名。 */
    private fun isNoiseText(raw: String): Boolean {
        val text = trimTail(raw).trim()
        if (text.isEmpty()) return true
        if (text.all { it in SEPARATOR_CHARS }) return true
        val lower = text.lowercase(Locale.ROOT)
        if (lower in TAGS) return true
        if (lower == "by" || lower.startsWith("by ")) return true
        if (text.startsWith("作者") || text.startsWith("著者") || text.startsWith("原作")) return true
        if (text.endsWith("著")) return true
        return EDITION.matches(text)
    }

    private fun cutAuthor(value: String): String {
        AUTHOR_COLON.find(value)?.let { match ->
            if (match.range.first > 0) return trimTail(value.substring(0, match.range.first))
        }
        AUTHOR_NAME.find(value)?.let { match ->
            if (match.range.first > 0) return trimTail(value.substring(0, match.range.first))
        }
        return value
    }

    private fun cutStatus(value: String): String {
        STATUS_TAIL.find(value)?.let { match ->
            if (match.range.first > 0) return trimTail(value.substring(0, match.range.first))
        }
        return value
    }

    private fun matchesWhole(pattern: Regex, text: String): Boolean {
        val match = pattern.find(text) ?: return false
        return match.range.first == 0 && match.range.last == text.lastIndex
    }

    private val DIGITS = Regex("[0-9]{1,4}")
    private val CN_RUN = Regex("[零〇一二三四五六七八九十两百千]{1,4}")

    private val CN_DIGIT_VALUE = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )

    private val UNICODE_ROMAN = mapOf(
        'Ⅰ' to "I", 'Ⅱ' to "II", 'Ⅲ' to "III", 'Ⅳ' to "IV", 'Ⅴ' to "V", 'Ⅵ' to "VI",
        'Ⅶ' to "VII", 'Ⅷ' to "VIII", 'Ⅸ' to "IX", 'Ⅹ' to "X", 'Ⅺ' to "XI", 'Ⅻ' to "XII",
        'Ⅼ' to "L", 'Ⅽ' to "C", 'Ⅾ' to "D", 'Ⅿ' to "M",
    )

    /**
     * 把剥到的卷号文本换成数字，合集内据此从前往后排：
     * `第3卷`→3、`十二冊`→12、`②`→2、`Ⅲ`→3、`上`→1、`续篇`→999。
     */
    private fun volumeNumber(raw: String): Int? {
        val token = raw.trim()
        if (token.isEmpty()) return null
        DIGITS.find(token)?.let { match -> return match.value.toIntOrNull() }
        token.firstOrNull { it in CIRCLED }?.let { ch -> return CIRCLED.indexOf(ch) + 1 }
        token.firstOrNull { it in UNICODE_ROMAN }?.let { ch ->
            return romanNumber(UNICODE_ROMAN.getValue(ch))
        }
        CN_RUN.find(token)?.let { match -> return cjkNumber(match.value) }
        val ascii = token.uppercase(Locale.ROOT)
        if (ascii.isNotEmpty() && ascii.length == token.length && ascii.all { it in "IVXLCDM" }) {
            return romanNumber(ascii)
        }
        return wordOrder(token)
    }

    private fun romanNumber(text: String): Int? {
        var total = 0
        var previous = 0
        for (ch in text.reversed()) {
            val value = when (ch) {
                'I' -> 1
                'V' -> 5
                'X' -> 10
                'L' -> 50
                'C' -> 100
                'D' -> 500
                'M' -> 1000
                else -> return null
            }
            total += if (value < previous) -value else value
            if (value > previous) previous = value
        }
        return total.takeIf { it in 1..3999 }
    }

    /** 中文数字只认 1–99；`一百`、`廿` 这类保持 null，交给原顺序兜底。 */
    private fun cjkNumber(text: String): Int? {
        if (text.isEmpty() || text.any { it == '百' || it == '千' }) return null
        if (text == "十") return 10
        val ten = text.indexOf('十')
        if (ten < 0) {
            if (text.length != 1) return null
            return CN_DIGIT_VALUE[text[0]]
        }
        val head = text.substring(0, ten)
        val tail = text.substring(ten + 1)
        val tens = if (head.isEmpty()) 1 else head.singleOrNull()?.let { CN_DIGIT_VALUE[it] } ?: return null
        val ones = if (tail.isEmpty()) 0 else tail.singleOrNull()?.let { CN_DIGIT_VALUE[it] } ?: return null
        return tens * 10 + ones
    }

    private fun wordOrder(token: String): Int? = when {
        token.any { it in "续續终終尾完" } -> 999
        token.any { it in "后後下" } -> 3
        token.any { it == '中' } -> 2
        token.any { it in "上前序" } -> 1
        else -> null
    }

    private fun asciiLetterAt(value: String, index: Int): Boolean =
        index in value.indices && (value[index] in 'a'..'z' || value[index] in 'A'..'Z')

    private fun trimTail(value: String): String = TAIL_JUNK.replace(value.trim(), "").trim()

    private fun normalize(value: String): String {
        val out = StringBuilder(value.length)
        for (ch in value) {
            out.append(
                when (ch) {
                    in '０'..'９' -> '0' + (ch - '０')
                    '　' -> ' '
                    else -> ch
                },
            )
        }
        return SPACE.replace(out, " ").trim()
    }
}
