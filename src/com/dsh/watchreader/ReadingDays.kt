package com.dsh.watchreader

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 每日阅读时长的纯计算：本地日期键、跨零点拆分、本周七天。
 *
 * 日期键统一为本地时区 ISO "yyyy-MM-dd"，字符串序即时间序，可直接比较与裁剪。
 * 全部方法无副作用，时区 / 时点均可注入，便于在 JVM 上单独验证。
 */
internal object ReadingDays {
    /** 每日时长最多保留的天数（含今天），防止 SharedPreferences 无界增长。 */
    const val KEEP_DAYS = 30

    private val WEEK_LABELS = arrayOf("一", "二", "三", "四", "五", "六", "日")

    @JvmStatic fun zone(): ZoneId = ZoneId.systemDefault()

    /** epoch 毫秒 → 本地日期键。 */
    @JvmStatic fun key(wallMs: Long): String = key(wallMs, zone())

    @JvmStatic fun key(wallMs: Long, z: ZoneId): String =
        Instant.ofEpochMilli(wallMs).atZone(z).toLocalDate().toString()

    @JvmStatic fun todayKey(): String = LocalDate.now(zone()).toString()

    /**
     * 把从 [startMs] 开始、持续 [seconds] 秒的一段阅读拆到它经过的每个本地自然日。
     * 返回的秒数之和严格等于 [seconds]（不足一秒的余量归入最后一天）。
     */
    @JvmStatic fun split(startMs: Long, seconds: Int): LinkedHashMap<String, Int> =
        split(startMs, seconds, zone())

    @JvmStatic fun split(startMs: Long, seconds: Int, z: ZoneId?): LinkedHashMap<String, Int> {
        val out = LinkedHashMap<String, Int>()
        if (seconds <= 0) return out
        val zone = z!!
        val endMs = startMs + seconds * 1000L
        var cursor = startMs
        var left = seconds
        // 正常阅读最多跨 1～2 天；上限 4000 天只是防御异常时间戳导致的死循环。
        for (guard in 0 until 4000) {
            if (cursor >= endMs) break
            val day = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
            var next = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            if (next <= cursor) next = cursor + 24L * 3600L * 1000L
            val segEnd = minOf(endMs, next)
            // 最后一段取剩余秒数，避免每段向下取整丢秒。
            val part = if (segEnd >= endMs) left else ((segEnd - cursor) / 1000L).toInt()
            if (part > 0) {
                val k = day.toString()
                out[k] = (out[k] ?: 0) + part
                left -= part
            }
            cursor = segEnd
        }
        if (left > 0) {
            val k = key(endMs - 1, zone)
            out[k] = (out[k] ?: 0) + left
        }
        return out
    }

    /** 本周一至周日的日期键（周一为第一天）。 */
    @JvmStatic fun weekKeys(): Array<String> = weekKeys(System.currentTimeMillis(), zone())

    @JvmStatic fun weekKeys(nowMs: Long, z: ZoneId): Array<String> {
        val today = Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate()
        val monday = today.minusDays(today.dayOfWeek.value - 1L)
        return Array(7) { monday.plusDays(it.toLong()).toString() }
    }

    /** 今天在本周七天中的下标（0 = 周一）。 */
    @JvmStatic fun todayIndex(): Int = todayIndex(System.currentTimeMillis(), zone())

    @JvmStatic fun todayIndex(nowMs: Long, z: ZoneId): Int =
        Instant.ofEpochMilli(nowMs).atZone(z).dayOfWeek.value - 1

    @JvmStatic fun weekLabel(index: Int): String = WEEK_LABELS[index.coerceIn(0, 6)]

    /** 保留最近 [keepDays] 天时，小于该键的每日记录可以删除。 */
    @JvmStatic fun cutoffKey(keepDays: Int): String = cutoffKey(System.currentTimeMillis(), keepDays, zone())

    @JvmStatic fun cutoffKey(nowMs: Long, keepDays: Int, z: ZoneId): String {
        val today = Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate()
        return today.minusDays((keepDays - 1).coerceAtLeast(0).toLong()).toString()
    }
}
