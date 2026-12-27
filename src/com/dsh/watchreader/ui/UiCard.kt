package com.dsh.watchreader.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.dsh.watchreader.Ui

/**
 * 卡片绘制与布局的唯一入口。
 *
 * 规格、最小高度、圆角、内边距与描边透明度集中在这里，页面只描述「是哪一种卡」。
 * [draw] / [fill] 不创建任何对象，可在 onDraw 和动画帧中直接调用。
 */
internal object UiCard {
    enum class Style(
        val minHeight: Float,
        val padH: Float,
        val padV: Float,
        val outerRadius: Float,
        val innerRadius: Float,
        val groupGap: Float,
        val strokeAlpha: Int = Ui.OUTLINE_CARD,
    ) {
        REGULAR(
            minHeight = 48f,
            padH = 13f,
            padV = 6f,
            outerRadius = Ui.R_MEDIUM,
            innerRadius = Ui.R_INNER,
            groupGap = Ui.CARD_GROUP_GAP,
        ),
        CHILD(
            minHeight = 36f,
            padH = 13f,
            padV = 5f,
            outerRadius = Ui.R_MEDIUM,
            innerRadius = Ui.R_INNER,
            groupGap = Ui.CARD_GROUP_GAP,
        ),
        HERO(
            minHeight = 124f,
            padH = 13f,
            padV = 8f,
            outerRadius = Ui.R_CARD,
            innerRadius = Ui.R_INNER,
            groupGap = 6f,
        ),
        /** 阅读记录等「左侧信息 + 右侧进度环」横排主卡，不套用统计页大仪表盘高度。 */
        COMPACT_HERO(
            minHeight = 96f,
            padH = 13f,
            padV = 8f,
            outerRadius = Ui.R_MEDIUM,
            innerRadius = Ui.R_INNER,
            groupGap = 6f,
        ),
    }

    /** 统一绘制卡片填充与极细内描边；first/last 决定外/内圆角，expandT 驱动态底部圆角。 */
    fun draw(
        context: Context,
        canvas: Canvas,
        rect: RectF,
        fillPaint: Paint,
        strokeColor: Int,
        d: Float,
        style: Style = Style.REGULAR,
        first: Boolean = true,
        last: Boolean = true,
        expandT: Float? = null,
        alphaFactor: Float = 1f,
    ) {
        if (rect.width() <= 0.5f || rect.height() <= 0.5f) return
        val limit = minOf(rect.width(), rect.height()) / 2f
        val outer = (style.outerRadius * d).coerceIn(0f, limit)
        val inner = (style.innerRadius * d).coerceIn(0f, limit)
        val top = if (first) outer else inner
        val bottomBase = if (last) outer else inner
        val bottom = if (expandT == null) {
            bottomBase
        } else {
            M3eMotion.lerp(outer, bottomBase, expandT)
        }
        Ui.drawSurfaceMorph(canvas, rect, fillPaint, top, bottom)
        val alpha = (style.strokeAlpha * alphaFactor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        if (alpha > 0) {
            Ui.drawSurfaceStrokeMorph(context, canvas, rect, strokeColor, top, bottom, d, alpha)
        }
    }

    /** 仅填充：按压/高亮反馈等叠加层复用同一圆角，不再直接调用底层原语。 */
    fun fill(
        canvas: Canvas,
        rect: RectF,
        paint: Paint,
        d: Float,
        style: Style = Style.REGULAR,
        first: Boolean = true,
        last: Boolean = true,
        expandT: Float? = null,
    ) {
        if (rect.width() <= 0.5f || rect.height() <= 0.5f) return
        val limit = minOf(rect.width(), rect.height()) / 2f
        val outer = (style.outerRadius * d).coerceIn(0f, limit)
        val inner = (style.innerRadius * d).coerceIn(0f, limit)
        val top = if (first) outer else inner
        val bottomBase = if (last) outer else inner
        val bottom = if (expandT == null) bottomBase else M3eMotion.lerp(outer, bottomBase, expandT)
        Ui.drawSurfaceMorph(canvas, rect, paint, top, bottom)
    }

    /** 把卡片矩形按规格内缩写入 out，替代页面各自硬编码的 content 偏移。 */
    fun contentBounds(cardRect: RectF, out: RectF, d: Float, style: Style = Style.REGULAR) {
        val horizontal = style.padH * d
        val vertical = style.padV * d
        out.set(
            cardRect.left + horizontal,
            cardRect.top + vertical,
            maxOf(cardRect.left + horizontal, cardRect.right - horizontal),
            maxOf(cardRect.top + vertical, cardRect.bottom - vertical),
        )
    }

    /** 统一守住最小高度底线，返回像素高度。 */
    fun cardHeight(desiredHeightDp: Float, d: Float, style: Style = Style.REGULAR): Float =
        maxOf(desiredHeightDp, style.minHeight) * d

    /**
     * 页面卡片的统一横向外边距。不要用它代替按单行 Y 区间计算的圆屏弦长内缩；
     * 尤其不能把整屏 viewport 范围传给圆屏的 bandInset。
     */
    fun screenSideInset(d: Float): Float = Style.REGULAR.padH * d
}
