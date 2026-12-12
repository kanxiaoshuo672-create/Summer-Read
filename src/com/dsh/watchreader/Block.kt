package com.dsh.watchreader

import android.graphics.Bitmap
import android.text.StaticLayout

/** 阅读内容的最小单元：段落、标题、图片、分隔线。 */
open class Block(@JvmField val type: Int) {
    @JvmField var text: CharSequence? = null
    @JvmField var level: Int = 0
    @JvmField var image: String? = null
    @JvmField var center: Boolean = false

    // EPUB 计算样式；长度保留 CSS 单位，由 ReaderView 按当前字号/视口换算。
    @JvmField var alignment: String? = null
    @JvmField var textIndent: String? = null
    @JvmField var marginLeft: String? = null
    @JvmField var marginRight: String? = null
    @JvmField var marginTop: String? = null
    @JvmField var marginBottom: String? = null
    @JvmField var fontSize: String? = null
    @JvmField var lineHeight: String? = null
    @JvmField var underline: Boolean = false

    /** 资源超限/解析失败的提示块：不参与章节字符数和搜索坐标。 */
    @JvmField var notice: Boolean = false

    // 运行时渲染缓存
    @JvmField var layout: StaticLayout? = null
    @JvmField var bitmap: Bitmap? = null
    @JvmField var top: Int = 0
    @JvmField var height: Int = 0
    @JvmField var drawLeft: Int = 0 // Resolved at layout time, never parse CSS in the draw loop.

    internal fun copyForLayout() = Block(type).also { copy ->
        copy.text = text
        copy.level = level
        copy.image = image
        copy.center = center
        copy.alignment = alignment
        copy.textIndent = textIndent
        copy.marginLeft = marginLeft
        copy.marginRight = marginRight
        copy.marginTop = marginTop
        copy.marginBottom = marginBottom
        copy.fontSize = fontSize
        copy.lineHeight = lineHeight
        copy.underline = underline
        copy.notice = notice
    }

    companion object {
        const val TEXT = 0
        const val HEADING = 1
        const val IMAGE = 2
        const val HR = 3
        const val NAV_PREV = 4
        const val NAV_NEXT = 5
        const val END = 6

        @JvmStatic fun text(s: CharSequence?): Block = Block(TEXT).apply { text = s }

        @JvmStatic fun heading(s: CharSequence?, level: Int): Block = Block(HEADING).apply {
            text = s
            this.level = level
        }

        @JvmStatic fun image(path: String?): Block = Block(IMAGE).apply { image = path }

        @JvmStatic fun hr(): Block = Block(HR)

        @JvmStatic fun navPrev(text: String?): Block = Block(NAV_PREV).apply { this.text = text }

        @JvmStatic fun navNext(text: String?): Block = Block(NAV_NEXT).apply { this.text = text }

        @JvmStatic fun end(): Block = Block(END).apply { text = "— 全书完 —" }

        @JvmStatic fun notice(message: String?): Block = Block(TEXT).apply {
            text = message
            notice = true
        }
    }
}
