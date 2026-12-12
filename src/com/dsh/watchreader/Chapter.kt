package com.dsh.watchreader

/** 一章：标题 + 若干块。chars 用于章内定位，weight 用于整书进度估算。 */
open class Chapter {
    @JvmField var title: String? = ""
    @JvmField val blocks = ArrayList<Block>()
    @JvmField var chars: Int = 0
    @JvmField var weight: Int = 0

    /**
     * 非空表示本章只能部分显示（资源超限、XHTML 损坏、资源缺失）。
     * ReaderChapterLayout 会在正文末尾追加一条提示块，不写入 chars/搜索坐标，
     * 避免“静默变成空白章节”。
     */
    @JvmField var error: String? = null
}
