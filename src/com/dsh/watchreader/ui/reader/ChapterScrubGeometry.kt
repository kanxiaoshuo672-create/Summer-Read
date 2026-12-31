package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.ui.library.LibraryGeometry
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 目录页快滑的纯 Kotlin 几何。
 *
 * 这里不持有 Canvas / MotionEvent / View，所有页面动画与触摸判断都复用同一套
 * 卡片边界、圆屏安全圆和角度映射，避免绘制、普通点按与轨道热区各算一套。
 */
internal object ChapterScrubGeometry {
    const val ARC_HALF_DEG = 65f
    const val ARC_SPAN_DEG = ARC_HALF_DEG * 2f
    /** LIST 态引导流光的半径内缩；触摸安全圆必须能覆盖它。 */
    const val GUIDE_INSET_DP = 3.2f
    const val SIDE_NONE = 0
    const val SIDE_LEFT = -1
    const val SIDE_RIGHT = 1

    /**
     * 轨道留在安全圆内 1dp。不能无条件照搬 ReaderChromeRenderer.drawSide() 的
     * 10.2dp 参考值：那会让弧轨在章节卡片上缘切进卡片内部。
     */
    private const val TRACK_INSET_DP = 5f
    /** 3.2dp 的 LIST 引导弧必须落在触摸安全圆内。 */
    private const val SAFE_INSET_DP = 2.5f
    private const val CARD_GAP_DP = 1.5f
    /** 热区向弧轨内侧最多扩 12dp；行间空隙再宽也不能一路扩到列表中间。 */
    private const val HOT_BAND_DP = 12f
    private const val MIN_SIZE = 64

    data class Metrics(
        val width: Int,
        val height: Int,
        val listTop: Float,
        val listBottom: Float,
        val scroll: Int,
        val rowH: Float,
        val unit: Float,
        val itemCount: Int,
    )

    data class CardBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom
    }

    data class Point(val x: Float, val y: Float)

    fun metrics(
        width: Int,
        height: Int,
        listTop: Float,
        listBottom: Float,
        scroll: Int,
        rowH: Float,
        unit: Float,
        itemCount: Int,
    ): Metrics = Metrics(width, height, listTop, listBottom, scroll, rowH, unit, itemCount)

    fun valid(m: Metrics): Boolean =
        m.width >= MIN_SIZE && m.height >= MIN_SIZE &&
            m.unit.isFinite() && m.unit > 0f &&
            m.rowH.isFinite() && m.rowH > 0f &&
            m.listTop.isFinite() && m.listBottom.isFinite() &&
            m.listBottom > m.listTop && m.itemCount > 0

    fun radius(m: Metrics): Float = min(m.width, m.height) / 2f

    /** 轨道线所在的半径；落在真实空白带内，留在物理圆边以内。 */
    fun trackRadius(m: Metrics): Float =
        if (m.unit <= 0f) 0f else (radius(m) - TRACK_INSET_DP * m.unit).coerceAtLeast(0f)

    /** 触摸允许到达的圆内安全半径，比物理边缘再缩进 2.5dp；覆盖外沿引导流光。 */
    fun safeRadius(m: Metrics): Float =
        if (m.unit <= 0f) 0f else (radius(m) - SAFE_INSET_DP * m.unit).coerceAtLeast(0f)

    /**
     * 与 TocView 绘制完全一致的卡片矩形。
     *
     * 卡片纵向位置随 [Metrics.scroll] 变化；左右边界继续使用 LibraryGeometry 的
     * 圆屏带内缩规则，并保留 13dp 下限与 8dp 回收，恢复更宽的阅读区域。
     */
    fun cardBounds(m: Metrics, row: Int): CardBounds {
        val y = m.listTop - m.scroll + row * m.rowH
        val top = y + 2f * m.unit
        val bottom = y + m.rowH - 6f * m.unit
        val band = LibraryGeometry.bandInset(
            m.width, m.height, m.listTop, m.listBottom, top, bottom, m.unit,
        )
        val left = maxOf(13f * m.unit, band - 8f * m.unit)
        return CardBounds(left, top, m.width - left, bottom)
    }

    /** 当前 Y 所在单元格的卡片（无论触摸点的 X 是否落在卡片内）。 */
    fun rowAtY(m: Metrics, y: Float): Int? {
        if (!valid(m) || y < m.listTop || y > m.listBottom) return null
        val row = floor((y - m.listTop + m.scroll) / m.rowH).toInt()
        return row.takeIf { it in 0 until m.itemCount }
    }

    /** 触摸点是否真正落在某张卡片内；空白带和卡片间隙返回 null。 */
    fun cardAt(m: Metrics, x: Float, y: Float): Int? {
        val row = rowAtY(m, y) ?: return null
        return row.takeIf { cardBounds(m, it).contains(x, y) }
    }

    /** 把屏幕点投影到左右镜像后的 -65..+65 角度。 */
    fun sideAngle(m: Metrics, x: Float, y: Float): Float {
        val dx = abs(x - m.width / 2f)
        val dy = y - m.height / 2f
        return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    }

    /**
     * 有效的左侧/右侧空白轨道起点。
     *
     * 必须同时满足：在安全圆内、角度在 ±65°、不在章节卡片上、与卡片边缘留有
     * 安全间距。尺寸不足或目录项 <=1 时返回 [SIDE_NONE]。
     */
    fun sideAt(m: Metrics, x: Float, y: Float): Int {
        if (!valid(m) || m.itemCount <= 1) return SIDE_NONE
        val cx = m.width / 2f
        val cy = m.height / 2f
        val dx = x - cx
        if (dx == 0f) return SIDE_NONE
        val side = if (dx < 0f) SIDE_LEFT else SIDE_RIGHT
        val dy = y - cy
        val distance = sqrt(dx * dx + dy * dy)
        if (distance > safeRadius(m)) return SIDE_NONE
        if (distance < (trackRadius(m) - HOT_BAND_DP * m.unit).coerceAtLeast(0f)) {
            return SIDE_NONE
        }
        val angle = Math.toDegrees(atan2(dy.toDouble(), abs(dx).toDouble())).toFloat()
        if (!angle.isFinite() || abs(angle) > ARC_HALF_DEG) return SIDE_NONE

        val row = rowAtY(m, y)
        if (row != null) {
            val card = cardBounds(m, row)
            if (card.contains(x, y)) return SIDE_NONE
            // 只有落在卡片纵向范围内时才需要避让卡片边缘；行间空隙本身是空白。
            if (y >= card.top && y <= card.bottom) {
                val gap = CARD_GAP_DP * m.unit
                if (side == SIDE_RIGHT && x <= card.right + gap) return SIDE_NONE
                if (side == SIDE_LEFT && x >= card.left - gap) return SIDE_NONE
            }
        }
        return side
    }

    fun isTrackStart(m: Metrics, x: Float, y: Float): Boolean = sideAt(m, x, y) != SIDE_NONE

    /** 当前滚动位置下，指定高度的一侧还有多少可用空白像素。 */
    fun blankWidth(m: Metrics, side: Int, y: Float): Float {
        if (!valid(m) || m.unit <= 0f) return 0f
        val cy = m.height / 2f
        val dy = y - cy
        val safe = safeRadius(m)
        val chord = sqrt((safe * safe - dy * dy).coerceAtLeast(0f))
        val edge = m.width / 2f + chord
        val row = rowAtY(m, y) ?: return edge - (m.width / 2f)
        val card = cardBounds(m, row)
        val gap = CARD_GAP_DP * m.unit
        return if (side == SIDE_RIGHT) edge - (card.right + gap) else (card.left - gap) - (m.width / 2f - chord)
    }

    /** 目录展示项 0..lastIndex 对应 -65..+65。 */
    fun angleForIndex(index: Int, itemCount: Int): Float {
        if (itemCount <= 1) return 0f
        val t = index.coerceIn(0, itemCount - 1) / (itemCount - 1).toFloat()
        return -ARC_HALF_DEG + ARC_SPAN_DEG * t
    }

    /** 角度先 clamp 到有效弧段，再 clamp 到目录展示项下标。 */
    fun indexForAngle(angle: Float, itemCount: Int): Int {
        if (itemCount <= 1) return 0
        if (!angle.isFinite()) return 0
        val clamped = angle.coerceIn(-ARC_HALF_DEG, ARC_HALF_DEG)
        val t = (clamped + ARC_HALF_DEG) / ARC_SPAN_DEG
        return (t * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
    }

    fun pointAt(m: Metrics, side: Int, angleDeg: Float, radius: Float): Point {
        val radians = Math.toRadians(angleDeg.toDouble())
        val direction = if (side == SIDE_LEFT) -1f else 1f
        return Point(
            m.width / 2f + direction * radius * cos(radians).toFloat(),
            m.height / 2f + radius * sin(radians).toFloat(),
        )
    }
}
