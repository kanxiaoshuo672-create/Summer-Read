package com.dsh.watchreader.data

/** 阅读时长的统一展示格式，避免 Prefs、备份导出和 UI 各写一份。 */
internal object ReadingDuration {
    fun duration(seconds: Int): String {
        val minutes = seconds / 60
        return when {
            seconds <= 0 -> "0分"
            seconds < 60 -> "不足1分"
            minutes < 60 -> "${minutes}分"
            else -> "${minutes / 60}h${minutes % 60}分"
        }
    }

    /** 统计卡片用的紧凑写法：不足 1 分写 <1分；满 1 小时用 h，分钟补两位。 */
    fun short(seconds: Int): String {
        val minutes = seconds / 60
        val rest = minutes % 60
        return when {
            seconds <= 0 -> "0分"
            seconds < 60 -> "<1分"
            minutes < 60 -> "${minutes}分"
            rest == 0 -> "${minutes / 60}h"
            else -> "${minutes / 60}h${rest.toString().padStart(2, '0')}"
        }
    }
}
