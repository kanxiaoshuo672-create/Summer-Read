package com.dsh.watchreader.ui.reader

import android.graphics.RectF
import com.dsh.watchreader.ui.UiCard
import kotlin.math.max

/** 阅读菜单分区编号，绘制和命中测试共用。 */
internal object ReaderMenuSection {
    const val HERO = -1
    const val AUTO = 1
    const val SPEED = 2
    const val SETTINGS = 4
    const val BOOKMARKS = 5
    const val PREV = 6
    const val NEXT = 7
    const val LIBRARY = 8
    const val CONTINUE = 9
    const val CROWN = 10
    const val ORIGIN = 11
    const val FONT = 12
    const val SEARCH = 13
    const val TOC = 0
}

/**
 * 阅读菜单的纯几何布局：只算矩形和滚动高度，不绘制、不读取业务状态。
 *
 * 拆出来之后，圆屏/表冠相关尺寸调整可以在 host-JVM 上覆盖，Canvas 绘制与
 * 触摸处理继续留在 ReaderMenuView。
 */
internal class ReaderMenuLayout {
    inner class Stepper {
        val minus = RectF()
        val plus = RectF()
    }

    val rects = Array(ReaderMenuSection.SEARCH + 1) { RectF() }
    val hero = RectF()
    val speed = Stepper()
    val crown = Stepper()
    val font = Stepper()
    private var contentHeight = 0f

    fun layout(width: Int, height: Int, d: Float, hasBookmarkOrigin: Boolean) {
        val gap = 8 * d
        // 与书架、书签一致的固定卡片外边距。这里不能对整屏高度求 bandInset：
        // 圆屏最底部的弧边内缩会让整页所有卡片同时被压到约半屏宽。
        val left = 13 * d
        val right = width - left
        hero.set(left, 48 * d, right, 124 * d)
        var y = hero.bottom + 7 * d
        if (hasBookmarkOrigin) y = addRow(ReaderMenuSection.ORIGIN, left, right, y, UiCard.Style.REGULAR.minHeight * d, gap)

        y = addRow(ReaderMenuSection.CONTINUE, left, right, y, UiCard.Style.REGULAR.minHeight * d, gap)
        val half = (right - left - gap) / 2f
        rects[ReaderMenuSection.PREV].set(left, y, left + half, y + UiCard.Style.REGULAR.minHeight * d)
        y = addRow(ReaderMenuSection.NEXT, left + half + gap, right, y, UiCard.Style.REGULAR.minHeight * d, gap)
        rects[ReaderMenuSection.TOC].set(left, y, left + half, y + 54 * d)
        y = addRow(ReaderMenuSection.BOOKMARKS, left + half + gap, right, y, 54 * d, gap)
        y = addRow(ReaderMenuSection.SEARCH, left, right, y, UiCard.Style.REGULAR.minHeight * d, 10 * d)

        y = addRow(ReaderMenuSection.AUTO, left, right, y, 48 * d, 7 * d)
        y = addRow(ReaderMenuSection.SPEED, left, right, y, 52 * d, 10 * d)
        y = addRow(ReaderMenuSection.FONT, left, right, y, 52 * d, 7 * d)
        y = addRow(ReaderMenuSection.SETTINGS, left, right, y, UiCard.Style.REGULAR.minHeight * d, 7 * d)
        y = addRow(ReaderMenuSection.CROWN, left, right, y, 52 * d, 7 * d)
        layoutSteppers(d)
        y = addRow(ReaderMenuSection.LIBRARY, left, right, y, UiCard.Style.REGULAR.minHeight * d, 0f)
        contentHeight = y + max(24 * d, height * .14f)
    }

    fun maxScroll(height: Int, d: Float): Int =
        max(0f, contentHeight - height + 10 * d).toInt()

    fun shifted(rect: RectF, scroll: Int): RectF =
        RectF(rect.left, rect.top - scroll, rect.right, rect.bottom - scroll)

    /** 绘制路径用的零分配版本：把滚动后的矩形写入调用方复用对象。 */
    fun shift(rect: RectF, scroll: Int, out: RectF): RectF {
        out.set(rect.left, rect.top - scroll, rect.right, rect.bottom - scroll)
        return out
    }

    fun stepper(type: Int): Stepper = when (type) {
        ReaderMenuSection.SPEED -> speed
        ReaderMenuSection.FONT -> font
        else -> crown
    }

    fun isStepper(type: Int): Boolean =
        type == ReaderMenuSection.SPEED || type == ReaderMenuSection.FONT || type == ReaderMenuSection.CROWN

    fun indexAt(x: Float, y: Float, scroll: Int, headerTop: Float, height: Int): Int {
        if (y < headerTop || y >= height) return ReaderMenuSection.HERO
        return rects.indexOfFirst { it.contains(x, y + scroll) }
    }

    fun stepperAt(type: Int, x: Float, y: Float, scroll: Int): Int {
        val stepper = stepper(type)
        return when {
            stepper.minus.contains(x, y + scroll) -> -1
            stepper.plus.contains(x, y + scroll) -> 1
            else -> 0
        }
    }

    private fun layoutSteppers(d: Float) {
        val size = 30 * d
        for (type in intArrayOf(ReaderMenuSection.SPEED, ReaderMenuSection.FONT, ReaderMenuSection.CROWN)) {
            val bounds = rects[type]
            val stepper = stepper(type)
            val right = bounds.right - 12 * d
            val top = bounds.centerY() - size / 2f
            stepper.plus.set(right - size, top, right, top + size)
            val minusRight = stepper.plus.left - 4 * d
            stepper.minus.set(minusRight - size, top, minusRight, top + size)
        }
    }

    private fun addRow(index: Int, left: Float, right: Float, y: Float, h: Float, gap: Float): Float {
        rects[index].set(left, y, right, y + h)
        return y + h + gap
    }
}
