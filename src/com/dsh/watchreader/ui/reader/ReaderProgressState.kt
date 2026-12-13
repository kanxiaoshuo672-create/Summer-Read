package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.engine.ReaderChapterLayout

/**
 * 阅读位置与进度的换算：末章末尾判定、续读偏移和首屏滚动目标。
 *
 * 这些换算直接决定进度百分比和重新打开时的落点。之前散在 ReaderView 里，
 * 现在集中成只依赖排版结果的小类，View 只读取换算结果来保存/绘制。
 */
internal class ReaderProgressState {
    /** 是否停在本书末章末尾：此时整本书的正文都已显示过。 */
    fun atBookEnd(
        layout: ReaderChapterLayout?,
        chapterIndex: Int,
        chapterCount: Int,
        scrollY: Float,
        maxScroll: Int,
    ): Boolean = layout != null && chapterIndex == chapterCount - 1 && scrollY >= maxScroll

    /**
     * 进度/续读位置：末章末尾记成章末，否则按视口首行字符偏移；
     * 还没有排版结果时回退到 model 记录的偏移。
     */
    fun progressOffset(
        layout: ReaderChapterLayout?,
        scrollY: Float,
        fallbackOffset: Int,
        atBookEnd: Boolean,
    ): Int = when {
        layout == null -> fallbackOffset
        atBookEnd -> layout.chapterChars
        else -> layout.charOffsetAt(scrollY)
    }

    /**
     * 续读偏移 → 首屏滚动目标。
     *
     * 已经读到章末（或保存的偏移越界）直接停在末尾，章首停在顶部，其余按该偏移
     * 第一行的顶边定位；不再按末尾块顶边反推，避免重新打开又回到 99%。
     */
    fun targetScroll(layout: ReaderChapterLayout, offset: Int): Float {
        val max = layout.maxScroll.toFloat()
        return when {
            offset == Int.MAX_VALUE || offset >= layout.chapterChars -> max
            offset <= 0 -> 0f
            else -> layout.topForOffset(offset).coerceIn(0f, max)
        }
    }
}
