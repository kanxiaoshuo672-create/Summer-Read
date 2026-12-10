package com.dsh.watchreader.backup

/**
 * 导出前修平历史版本留下的时长不一致数据。
 *
 * 旧版本可能只写了 `sec_total` 或只写了分书时长，严格校验会让这些用户永远无法
 * 导出备份。这里以“不丢累计时长”为原则：累计时长取 `sec_total` 与分书之和的
 * 较大值；每日数据只保留能落进累计时长的最新日期，边界日期按剩余额度截断。
 *
 * 纯计算，不做 I/O，便于在 JVM 测试中直接覆盖。
 */
internal object ReadingBackupSanitizer {
    data class Normalized(
        val totalSeconds: Int,
        val days: List<ReadingBackupDay>,
        val dayBooks: List<ReadingBackupDayBook> = emptyList(),
    )

    fun normalize(
        storedTotalSeconds: Int,
        days: Map<String, Int>,
        bookSeconds: List<Int>,
        dayBooks: List<ReadingBackupDayBook> = emptyList(),
    ): Normalized {
        val bookSum = bookSeconds.sumOf { it.toLong() }
        if (bookSum > Int.MAX_VALUE) throw ReadingBackupException("累计阅读时长超出范围")
        val total = maxOf(bookSum, storedTotalSeconds.coerceAtLeast(0).toLong())

        val kept = ArrayList<ReadingBackupDay>()
        var remaining = total
        // 日期是 ISO 字符串，倒序即“从新到旧”；超出的旧数据优先让位给近期数据。
        for ((date, seconds) in days.entries.sortedByDescending { it.key }) {
            if (remaining <= 0) break
            val value = seconds.toLong().coerceAtLeast(0)
            if (value <= 0) continue
            val part = minOf(value, remaining)
            kept.add(ReadingBackupDay(date, part.toInt()))
            remaining -= part
        }
        // 每日明细必须落在保留下来的日期里，且同一天各书的秒数不能超过该天总量；
        // 否则恢复后会出现“明细比每日统计还多”的不一致。
        val limits = kept.associate { it.date to it.seconds }
        val normalizedDetails = ArrayList<ReadingBackupDayBook>()
        for ((date, items) in dayBooks.groupBy { it.date }) {
            var remaining = limits[date] ?: continue
            for (item in items.sortedBy { it.name }) {
                val seconds = minOf(item.seconds.coerceAtLeast(0), remaining)
                if (seconds > 0 || item.progress > 0) {
                    normalizedDetails.add(item.copy(seconds = seconds))
                }
                remaining -= seconds
            }
        }
        return Normalized(total.toInt(), kept.asReversed(), normalizedDetails)
    }
}
