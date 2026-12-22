package com.dsh.watchreader.reading.txt

/** 展示章节与物理章节的对应关系：一个超长物理章节会被拆成连续的几段。 */
internal class TxtChapterSections private constructor(
    val limit: Int,
    /** [starts] 长度为物理章节数 + 1，记录每个物理章节的第一段展示下标。 */
    private val starts: IntArray,
) {
    val total: Int = starts[starts.size - 1]

    fun physicalCount(): Int = starts.size - 1

    fun parts(physical: Int): Int = starts[physical + 1] - starts[physical]

    fun firstVirtual(physical: Int): Int = starts[physical]

    fun locate(virtual: Int): TxtSectionRef {
        var low = 0
        var high = physicalCount() - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            when {
                virtual < starts[middle] -> high = middle - 1
                virtual >= starts[middle + 1] -> low = middle + 1
                else -> return TxtSectionRef(middle, virtual - starts[middle])
            }
        }
        throw IndexOutOfBoundsException("TXT section $virtual of $total")
    }

    companion object {
        fun build(chapters: List<TxtChapterMeta>, limit: Int): TxtChapterSections {
            require(limit > 0) { "TXT section limit must be positive" }
            val starts = IntArray(chapters.size + 1)
            var total = 0L
            for (logical in chapters.indices) {
                starts[logical] = total.toInt()
                val visible = chapters[logical].visibleChars.coerceAtLeast(0)
                val parts = if (visible == 0) 1 else ((visible.toLong() + limit - 1L) / limit).toInt()
                total += parts
                require(total <= Int.MAX_VALUE) { "TXT section count overflow" }
            }
            starts[chapters.size] = total.toInt()
            return TxtChapterSections(limit, starts)
        }

        /** 只给标题编号用；支持长章被拆成上千段的情况。 */
        fun sectionTitle(base: String, part: Int): String =
            if (part <= 0) base else "$base 第${chineseNumber(part + 1)}段"

        private fun chineseNumber(value: Int): String {
            if (value <= 0) return value.toString()
            if (value >= 100_000) return value.toString()
            val digits = "零一二三四五六七八九"
            val units = intArrayOf(10_000, 1_000, 100, 10)
            val names = arrayOf("万", "千", "百", "十")
            var left = value
            val builder = StringBuilder()
            var pendingZero = false
            for (index in units.indices) {
                val unit = units[index]
                val digit = left / unit
                left %= unit
                if (digit == 0) {
                    if (builder.isNotEmpty() && left > 0) pendingZero = true
                    continue
                }
                if (pendingZero) {
                    builder.append('零')
                    pendingZero = false
                }
                if (unit == 10 && digit == 1 && builder.isEmpty()) {
                    // 十、十一，不写“一十”。
                } else {
                    builder.append(digits[digit])
                }
                builder.append(names[index])
            }
            if (left > 0) {
                if (pendingZero) builder.append('零')
                builder.append(digits[left])
            }
            return builder.toString()
        }
    }
}

internal data class TxtSectionRef(val physical: Int, val part: Int)
