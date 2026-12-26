package com.dsh.watchreader.data.preferences

import org.json.JSONArray

/** 某一天、某一本书的阅读明细；progress 是当天新增的百分点（估算值）。 */
internal data class DayBookReading(
    val date: String,
    val book: String,
    val seconds: Int,
    val progress: Int,
    /** 新版权威身份；旧版兼容路径可能为空。 */
    val bookId: String = "",
)

/** 备份/恢复使用的统计快照；所有维度来自同一个 reader 文件快照。 */
internal data class ReadingStatsBackupValues(
    val totalSeconds: Int,
    val days: Map<String, Int>,
    val bookSeconds: Map<String, Int>,
    val dayBooks: List<DayBookReading>,
    val lastPercent: Map<String, Int>,
    /** 新版稳定身份视图；旧备份没有这些字段时为空。 */
    val bookSecondsById: Map<String, Int> = emptyMap(),
    val dayBooksById: List<DayBookReading> = emptyList(),
    val lastPercentById: Map<String, Int> = emptyMap(),
    val titlesById: Map<String, String> = emptyMap(),
)

/**
 * 统计键格式解析的共享工具。
 *
 * 键名本身是 9.6.2 及更早版本的持久化协议，查询、写入、迁移和备份必须使用
 * 同一套解析规则；放在这里避免各组件各写一份后出现兼容偏差。
 */
internal object ReadingStatisticsParsing {
    fun parseDayBook(key: String, prefix: String): Pair<String, String>? {
        if (!key.startsWith(prefix)) return null
        val rest = key.substring(prefix.length)
        val separator = rest.indexOf('|')
        if (separator <= 0 || separator >= rest.length - 1) return null
        return rest.substring(0, separator) to rest.substring(separator + 1)
    }

    fun decodeApplied(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optString(index, "").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
