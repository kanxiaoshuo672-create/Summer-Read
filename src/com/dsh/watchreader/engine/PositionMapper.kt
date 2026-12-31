package com.dsh.watchreader.engine

/**
 * 阅读进度的唯一坐标换算入口。
 *
 * 坐标约定（TXT 与 EPUB 共用）：
 * - 章内偏移 [offset] 一律是 **UTF-16 code unit**，与 `String.length`、
 *   `StaticLayout.getLineStart()`、`BookSearch.Result.offset` 完全一致；
 *   Emoji / 代理对占 2 个 code unit，不做 code point 换算。
 * - 偏移只统计“可见正文”：TXT 为去掉行首行尾空白后的 Block 文本长度，
 *   EPUB 为 Block 文本（含空白折叠后的空白）长度；图片、分隔线、导航块不占偏移。
 * - 章内进度是 [0,1] 的比例，整书进度按章权重累计；读者持久化仍然只保存
 *   (chapter, offset, percent)，旧数据可直接读取。
 * - 统一定位信息是可选的额外位置描述。它恢复成功后仍必须落到上面的
 *   canonical (chapter, offset)，不改变 UTF-16 或“只计可见正文”的约定。
 *
 * 这里集中处理 clamp、零章节和 Long 溢出，避免 TxtBook/EpubBook 各写一份
 * 略有差异的百分比公式。
 */
internal object PositionMapper {
    /** 文档和测试共用的单位说明，避免实现者误解成 Unicode code point。 */
    const val UNIT = "UTF-16 code unit"

    fun clampOffset(offset: Int, chars: Int): Int {
        if (chars <= 0) return 0
        return offset.coerceIn(0, chars)
    }

    /** 章内比例；空章节固定为 0，避免除以零和 NaN。 */
    fun ratio(offset: Int, chars: Int): Double {
        if (chars <= 0) return 0.0
        val clamped = clampOffset(offset, chars)
        return clamped.toDouble() / chars.toDouble()
    }

    /**
     * 把章内比例换算成整书百分比。
     *
     * 权重用 Long 传入，计算过程用 Double，最后才取整；这样 100MB 级权重
     * 也不会在 `weight * 100` 时溢出。结果保证 0..100，且 ratio=1 时正好
     * 落在本章末尾（下一章起点），跨章不会倒退。
     */
    fun percent(weightBefore: Long, weight: Long, ratio: Double, totalWeight: Long): Int {
        if (totalWeight <= 0L || weight <= 0L) return 0
        val before = weightBefore.coerceAtLeast(0L).toDouble()
        val within = weight.toDouble() * ratio.coerceIn(0.0, 1.0)
        val position = (before + within).coerceIn(0.0, totalWeight.toDouble())
        return (position * 100.0 / totalWeight.toDouble()).toInt().coerceIn(0, 100)
    }

    /** 已算好整书位置时使用；仍走同一套 clamp。 */
    fun percentOf(position: Long, totalWeight: Long): Int {
        if (totalWeight <= 0L) return 0
        val clamped = position.coerceIn(0L, totalWeight)
        return (clamped * 100.0 / totalWeight.toDouble()).toInt().coerceIn(0, 100)
    }
}
