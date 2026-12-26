package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubFootnote
import com.dsh.watchreader.epub.EpubLinkSpan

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

    /** EPUB 内部锚点：XHTML id → 本章 UTF-16 字符偏移；仅内部目录跳转使用。 */
    internal val anchors: HashMap<String, Int> = HashMap()

    /** 正文超链接；解析时先保留原始 href，EpubBook 在章节坐标确定后分类。 */
    @JvmField internal val links: ArrayList<EpubLinkSpan> = ArrayList()

    /** 本章脚注目标：id → 内容。脚注正文不进入 blocks/chars。 */
    @JvmField internal val footnotes: HashMap<String, EpubFootnote> = HashMap()
}
