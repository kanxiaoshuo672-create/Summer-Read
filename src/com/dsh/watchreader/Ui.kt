package com.dsh.watchreader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import com.dsh.watchreader.data.preferences.SettingsDataStore
import com.dsh.watchreader.repository.SettingsRepository
import java.util.Locale

/**
 * M3 Expressive 设计令牌：颜色角色、形状与字阶。
 *
 * 颜色数组前 5 项保持旧下标（底/正文/次要/表面/主色），后面追加
 * primary container、secondary/tertiary、surface container、outline、error 等角色，
 * 现有页面不需要一次性重写就能吃到新色板。
 */
class Ui private constructor() {
    companion object {
        @JvmField val BODY_FACE: Typeface = Typeface.SANS_SERIF
        @JvmField val LABEL_FACE: Typeface = Typeface.create(BODY_FACE, 500, false)
        @JvmField val TITLE_FACE: Typeface = Typeface.create(BODY_FACE, 600, false)

        // QR codes require stable contrast, independent of the selected theme.
        const val QR_FOREGROUND = Color.BLACK
        const val QR_BACKGROUND = Color.WHITE

        internal const val DESIGN_WIDTH = 233f
        internal const val FALLBACK_DIAMETER_PX = 466
        internal const val LIBRARY_LONG_PRESS_MS = 600L
        internal const val BOOKMARK_LONG_PRESS_MS = 520L
        internal const val READER_LONG_PRESS_MS = 550L
        internal const val CONFIRM_TIMEOUT_MS = 3200L

        @JvmStatic
        @JvmName("roundScreenRadius")
        internal fun roundScreenRadius(width: Float, height: Float): Float {
            return Math.min(width, height) / 2f
        }

        @JvmStatic
        @JvmName("roundScreenHalfChord")
        internal fun roundScreenHalfChord(width: Float, height: Float, y: Float): Float {
            val radius = roundScreenRadius(width, height)
            if (radius <= 0f) return 0f
            val dy = Math.max(-radius, Math.min(radius, y - height / 2f))
            return Math.sqrt(Math.max(0f, radius * radius - dy * dy).toDouble()).toFloat()
        }

        @JvmStatic
        @JvmName("roundScreenInset")
        internal fun roundScreenInset(width: Float, height: Float, y: Float, padding: Float): Float {
            return width / 2f - roundScreenHalfChord(width, height, y) + padding
        }

        @JvmStatic
        @JvmName("readingFace")
        internal fun readingFace(c: Context): Typeface {
            return when (SettingsRepository.get(c).current.fontFace) {
                0 -> Typeface.DEFAULT
                2 -> Typeface.SERIF
                else -> BODY_FACE
            }
        }

        // 颜色角色下标
        const val C_BG = 0
        const val C_ON_SURFACE = 1
        const val C_ON_SURFACE_VARIANT = 2
        const val C_SURFACE = 3
        const val C_PRIMARY = 4
        const val C_ON_PRIMARY = 5
        const val C_PRIMARY_CONTAINER = 6
        const val C_ON_PRIMARY_CONTAINER = 7
        const val C_SECONDARY = 8
        const val C_SECONDARY_CONTAINER = 9
        const val C_ON_SECONDARY_CONTAINER = 10
        const val C_TERTIARY = 11
        const val C_TERTIARY_CONTAINER = 12
        const val C_ON_TERTIARY_CONTAINER = 13
        const val C_SURFACE_LOW = 14
        const val C_SURFACE_HIGH = 15
        const val C_OUTLINE = 16
        const val C_ERROR = 17
        const val C_ON_ERROR = 18
        const val C_SCRIM = 19

        // 描边透明度的统一阶梯：分割线、列表边界、悬浮层、卡片内描边各用一档。
        const val OUTLINE_FAINT = ThemePalette.OUTLINE_FAINT
        const val OUTLINE_DIVIDER = ThemePalette.OUTLINE_DIVIDER
        const val OUTLINE_STRONG = ThemePalette.OUTLINE_STRONG
        const val OUTLINE_CARD = ThemePalette.OUTLINE_CARD
        /** 次要文字在卡片上仍达到 WCAG AA 的统一透明度。 */
        const val TEXT_SECONDARY_ALPHA = ThemePalette.TEXT_SECONDARY_ALPHA

        /** 尺寸单位：以 233dp 宽（466px 圆屏）为基准，按屏幕实际宽度归一。 */
        @Volatile private var unitCacheWidth = -1
        @Volatile private var unitCacheHeight = -1
        @Volatile private var unitCacheDpi = -1
        @Volatile private var unitCacheValue = 0f

        @JvmStatic
        fun unit(c: Context): Float {
            val m = c.resources.displayMetrics
            val width = Math.min(m.widthPixels, m.heightPixels)
            val height = Math.max(m.widthPixels, m.heightPixels)
            val dpi = SettingsRepository.get(c).current.dpi
            if (width == unitCacheWidth && height == unitCacheHeight && dpi == unitCacheDpi) {
                return unitCacheValue
            }
            val base = (if (width <= 0) FALLBACK_DIAMETER_PX else width) / DESIGN_WIDTH
            val scale = dpi / SettingsDataStore.DPI_BASE.toFloat()
            val value = Math.max(1.2f, Math.min(4.5f, base * scale))
            unitCacheWidth = width
            unitCacheHeight = height
            unitCacheDpi = dpi
            unitCacheValue = value
            return value
        }

        @JvmStatic
        fun dp(c: Context, v: Float): Float = v * unit(c)

        @JvmStatic
        fun dpi(c: Context, v: Float): Int = Math.round(dp(c, v))

        @JvmStatic
        fun sp(c: Context, v: Float): Float = v * unit(c)

        @JvmStatic
        fun isDark(theme: Int): Boolean = theme <= 1

        /**
         * 主题色板缓存：阅读页自动滚屏每帧都会取一次，不能每次新建 20 元素的 int[]。
         * 返回的是进程内共享的只读数组，调用方不得修改元素。
         */
        private val paletteCache = arrayOfNulls<IntArray>(6)

        // 列表/卡片绘制路径的复用对象。onDraw 里禁止每次 new Path/Paint。
        private val surfacePath = Path()
        private val surfaceRadii = FloatArray(8)
        private val strokeRect = RectF()
        private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val surfaceStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val chevronPath = Path()
        private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        @JvmStatic
        fun palette(c: Context): IntArray {
            val themeIndex = SettingsRepository.get(c).current.theme
            val slot = if (themeIndex in 0..4) themeIndex else 5
            paletteCache[slot]?.let { return it }
            val created = theme(themeIndex)
            paletteCache[slot] = created
            return created
        }

        @JvmStatic
        fun cardRadius(c: Context): Float = R_CARD * unit(c)

        /** 卡片内嵌元素（开关行、分卷行、提示卡）的次级圆角，与卡片外圆角同族。 */
        @JvmStatic
        fun innerCardRadius(c: Context): Float = R_INNER * unit(c)

        /** Grouped List 组内卡片缝隙：与内圆角一起消除紧贴卡片之间的深内凹接缝。 */
        @JvmStatic
        fun cardGroupGap(c: Context): Float = CARD_GROUP_GAP * unit(c)

        @JvmStatic
        fun xlRadius(c: Context): Float = R_XL * unit(c)

        @JvmStatic
        fun sheetRadius(c: Context): Float = R_SHEET * unit(c)

        /** Named surface roles, without ad-hoc tint overlays or gradients. */
        @Suppress("UNUSED_PARAMETER")
        @JvmStatic
        fun cardColor(c: Context?, t: IntArray): Int = t[C_SURFACE]

        /** 列表/设置卡片的低层表面；与 [cardColor] 分开命名，避免调用点再猜下标。 */
        @Suppress("UNUSED_PARAMETER")
        @JvmStatic
        fun cardLowColor(c: Context?, t: IntArray): Int = t[C_SURFACE_LOW]

        @Suppress("UNUSED_PARAMETER")
        @JvmStatic
        fun cardHighColor(c: Context?, t: IntArray): Int = t[C_SURFACE_HIGH]

        /**
         * 卡片水平安全边距令牌。设置页的 10% 圆屏安全区优先，窄屏保底 12 unit；
         * 书架/统计尚未迁移的固定内缩保持现状，避免一次性改变排版宽度。
         */
        @JvmStatic
        fun cardHorizontalPad(width: Float, unit: Float): Float = maxOf(width * .10f, 12f * unit)

        /**
         * 共用圆角计算：首/尾卡片用外圆角，组内用内圆角。
         * 返回 -1 表示四个角不完全相同，角半径已写入 [surfaceRadii]。
         */
        private fun surfaceRadius(ctx: Context, first: Boolean, last: Boolean): Float =
            surfaceRadius(first, last, unit(ctx))

        private fun surfaceRadius(first: Boolean, last: Boolean, d: Float): Float {
            val outer = R_CARD * d
            val inner = R_INNER * d
            val a = if (first) outer else inner
            val b = if (last) outer else inner
            if (a == b) return a
            surfaceRadii[0] = a; surfaceRadii[1] = a
            surfaceRadii[2] = a; surfaceRadii[3] = a
            surfaceRadii[4] = b; surfaceRadii[5] = b
            surfaceRadii[6] = b; surfaceRadii[7] = b
            return -1f
        }

        /** Connected settings/list surface. Caller chooses the fill color. */
        @JvmStatic
        fun drawSurface(ctx: Context, canvas: Canvas, r: RectF, paint: Paint, first: Boolean, last: Boolean) {
            drawSurface(ctx, canvas, r, paint, first, last, unit(ctx))
        }

        /** 调用方已在入口取好尺寸单位时使用，避免重复查询设置。 */
        @JvmStatic
        fun drawSurface(
            ctx: Context,
            canvas: Canvas,
            r: RectF,
            paint: Paint,
            first: Boolean,
            last: Boolean,
            d: Float,
        ) {
            val uniform = surfaceRadius(first, last, d)
            if (uniform >= 0f) {
                canvas.drawRoundRect(r, uniform, uniform, paint)
                return
            }
            surfacePath.reset()
            surfacePath.addRoundRect(r, surfaceRadii, Path.Direction.CW)
            canvas.drawPath(surfacePath, paint)
        }

        /**
         * 卡片极细内描边：把描边路径内缩半个线宽后直接描边，
         * 不再 save/clipPath/restore。统一圆角走 drawRoundRect，仅异形圆角用 Path。
         */
        @JvmStatic
        fun drawSurfaceStroke(
            ctx: Context,
            canvas: Canvas,
            r: RectF,
            color: Int,
            first: Boolean,
            last: Boolean,
            alpha: Int = OUTLINE_CARD,
        ) {
            drawSurfaceStroke(ctx, canvas, r, color, first, last, unit(ctx), alpha)
        }

        @JvmStatic
        fun drawSurfaceStroke(
            ctx: Context,
            canvas: Canvas,
            r: RectF,
            color: Int,
            first: Boolean,
            last: Boolean,
            d: Float,
            alpha: Int = OUTLINE_CARD,
        ) {
            val strokeWidth = maxOf(1f, 0.7f * d)
            val half = strokeWidth / 2f
            strokeRect.set(r.left + half, r.top + half, r.right - half, r.bottom - half)
            if (strokeRect.right <= strokeRect.left || strokeRect.bottom <= strokeRect.top) return
            val p = surfaceStrokePaint
            p.style = Paint.Style.STROKE
            p.color = withAlpha(color, alpha)
            p.strokeWidth = strokeWidth
            val uniform = surfaceRadius(first, last, d)
            if (uniform >= 0f) {
                val radius = maxOf(0f, uniform - half)
                canvas.drawRoundRect(strokeRect, radius, radius, p)
                return
            }
            for (index in surfaceRadii.indices) {
                surfaceRadii[index] = maxOf(0f, surfaceRadii[index] - half)
            }
            surfacePath.reset()
            surfacePath.addRoundRect(strokeRect, surfaceRadii, Path.Direction.CW)
            canvas.drawPath(surfacePath, p)
        }

        /**
         * 动效专用：上下圆角分别给出，用于合集头在 R_CARD / R_INNER 之间连续形变。
         * 与 [drawSurface] 共用路径与 Paint，不产生帧内分配。
         */
        @JvmStatic
        fun drawSurfaceMorph(
            canvas: Canvas,
            r: RectF,
            paint: Paint,
            topRadius: Float,
            bottomRadius: Float,
        ) {
            val uniform = morphSurfaceRadius(topRadius, bottomRadius)
            if (uniform >= 0f) {
                canvas.drawRoundRect(r, uniform, uniform, paint)
                return
            }
            surfacePath.reset()
            surfacePath.addRoundRect(r, surfaceRadii, Path.Direction.CW)
            canvas.drawPath(surfacePath, paint)
        }

        @JvmStatic
        fun drawSurfaceStrokeMorph(
            ctx: Context,
            canvas: Canvas,
            r: RectF,
            color: Int,
            topRadius: Float,
            bottomRadius: Float,
            alpha: Int = OUTLINE_CARD,
        ) {
            drawSurfaceStrokeMorph(ctx, canvas, r, color, topRadius, bottomRadius, unit(ctx), alpha)
        }

        @JvmStatic
        fun drawSurfaceStrokeMorph(
            ctx: Context,
            canvas: Canvas,
            r: RectF,
            color: Int,
            topRadius: Float,
            bottomRadius: Float,
            d: Float,
            alpha: Int = OUTLINE_CARD,
        ) {
            val strokeWidth = maxOf(1f, 0.7f * d)
            val half = strokeWidth / 2f
            strokeRect.set(r.left + half, r.top + half, r.right - half, r.bottom - half)
            if (strokeRect.right <= strokeRect.left || strokeRect.bottom <= strokeRect.top) return
            val p = surfaceStrokePaint
            p.style = Paint.Style.STROKE
            p.color = withAlpha(color, alpha)
            p.strokeWidth = strokeWidth
            val uniform = morphSurfaceRadius(topRadius, bottomRadius)
            if (uniform >= 0f) {
                val radius = maxOf(0f, uniform - half)
                canvas.drawRoundRect(strokeRect, radius, radius, p)
                return
            }
            for (index in surfaceRadii.indices) {
                surfaceRadii[index] = maxOf(0f, surfaceRadii[index] - half)
            }
            surfacePath.reset()
            surfacePath.addRoundRect(strokeRect, surfaceRadii, Path.Direction.CW)
            canvas.drawPath(surfacePath, p)
        }

        @JvmStatic
        fun clipSurfaceMorph(
            canvas: Canvas,
            r: RectF,
            topRadius: Float,
            bottomRadius: Float,
        ) {
            val uniform = morphSurfaceRadius(topRadius, bottomRadius)
            surfacePath.reset()
            if (uniform >= 0f) {
                surfacePath.addRoundRect(r, uniform, uniform, Path.Direction.CW)
            } else {
                surfacePath.addRoundRect(r, surfaceRadii, Path.Direction.CW)
            }
            canvas.clipPath(surfacePath)
        }

        private fun morphSurfaceRadius(top: Float, bottom: Float): Float {
            if (top == bottom) return top
            surfaceRadii[0] = top
            surfaceRadii[1] = top
            surfaceRadii[2] = top
            surfaceRadii[3] = top
            surfaceRadii[4] = bottom
            surfaceRadii[5] = bottom
            surfaceRadii[6] = bottom
            surfaceRadii[7] = bottom
            return -1f
        }

        /**
         * 与 [drawSurface] 共用同一套圆角计算，把后续内容裁进卡片形状；
         * 避免按压底色、角标或预览文字在四角露出直边。
         */
        @JvmStatic
        fun clipSurface(ctx: Context, canvas: Canvas, r: RectF, first: Boolean, last: Boolean) {
            val uniform = surfaceRadius(ctx, first, last)
            surfacePath.reset()
            if (uniform >= 0f) {
                surfacePath.addRoundRect(r, uniform, uniform, Path.Direction.CW)
            } else {
                surfacePath.addRoundRect(r, surfaceRadii, Path.Direction.CW)
            }
            canvas.clipPath(surfacePath)
        }

        /** 文本基线：让文字视觉中心落在 [centerY]，替代手写 +5 / textSize*0.35 之类的魔数。 */
        @JvmStatic
        fun baseline(ascent: Float, descent: Float, centerY: Float): Float =
            centerY - (ascent + descent) / 2f

        const val CHEVRON_RIGHT = 0
        const val CHEVRON_DOWN = 1
        const val CHEVRON_LEFT = 2
        const val CHEVRON_UP = 3

        /**
         * 全站复用的矢量 chevron。strokeWidth <= 0 时画实心三角（书架展开/收起），
         * 否则画圆头描边折线（设置页右箭头），不创建新 Path/Paint。
         */
        @JvmStatic
        fun drawChevron(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            direction: Int,
            color: Int,
            size: Float,
            strokeWidth: Float = 0f,
        ) {
            val path = chevronPath
            path.reset()
            val stroked = strokeWidth > 0f
            if (direction == CHEVRON_DOWN) {
                if (stroked) {
                    path.moveTo(cx - size * .55f, cy - size * .30f)
                    path.lineTo(cx, cy + size * .35f)
                    path.lineTo(cx + size * .55f, cy - size * .30f)
                } else {
                    path.moveTo(cx - size, cy - size * .45f)
                    path.lineTo(cx + size, cy - size * .45f)
                    path.lineTo(cx, cy + size * .75f)
                }
            } else if (direction == CHEVRON_UP) {
                if (stroked) {
                    path.moveTo(cx - size * .55f, cy + size * .30f)
                    path.lineTo(cx, cy - size * .35f)
                    path.lineTo(cx + size * .55f, cy + size * .30f)
                } else {
                    path.moveTo(cx - size, cy + size * .45f)
                    path.lineTo(cx + size, cy + size * .45f)
                    path.lineTo(cx, cy - size * .75f)
                }
            } else if (direction == CHEVRON_LEFT) {
                if (stroked) {
                    path.moveTo(cx + size * .35f, cy - size * .75f)
                    path.lineTo(cx - size * .35f, cy)
                    path.lineTo(cx + size * .35f, cy + size * .75f)
                } else {
                    path.moveTo(cx + size * .45f, cy - size)
                    path.lineTo(cx - size * .75f, cy)
                    path.lineTo(cx + size * .45f, cy + size)
                }
            } else if (stroked) {
                path.moveTo(cx - size * .35f, cy - size * .75f)
                path.lineTo(cx + size * .35f, cy)
                path.lineTo(cx - size * .35f, cy + size * .75f)
            } else {
                path.moveTo(cx - size * .45f, cy - size)
                path.lineTo(cx + size * .75f, cy)
                path.lineTo(cx - size * .45f, cy + size)
            }
            val paint = chevronPaint
            paint.color = color
            if (stroked) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = strokeWidth
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
            } else {
                paint.style = Paint.Style.FILL
                path.close()
            }
            canvas.drawPath(path, paint)
        }

        /**
         * 自动滚屏胶囊的播放/暂停矢量图标。复用 chevron 的 Paint/Path，
         * 不再依赖 `▶` / `❚❚` 这类在不同字体下宽度不一致的 Unicode 字符。
         */
        @JvmStatic
        fun drawTransportIcon(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            size: Float,
            color: Int,
            pause: Boolean,
            strokeWidth: Float,
        ) {
            val p = chevronPaint
            p.color = color
            p.style = Paint.Style.FILL
            if (pause) {
                val half = size * .42f
                val bar = size * .28f
                val radius = bar / 2f
                canvas.drawRoundRect(
                    cx - half, cy - half, cx - half + bar, cy + half,
                    radius, radius, p,
                )
                canvas.drawRoundRect(
                    cx + half - bar, cy - half, cx + half, cy + half,
                    radius, radius, p,
                )
                return
            }
            val path = chevronPath
            path.reset()
            path.moveTo(cx - size * .42f, cy - size * .62f)
            path.lineTo(cx + size * .64f, cy)
            path.lineTo(cx - size * .42f, cy + size * .62f)
            path.close()
            canvas.drawPath(path, p)
        }

        @JvmStatic
        fun buttonRadius(c: Context, h: Float): Float = h / 2f

        @JvmStatic
        fun tabRadius(c: Context, h: Float): Float = h / 2f

        @JvmStatic
        fun switchWidth(c: Context): Float = 52 * unit(c)

        @JvmStatic
        fun switchHeight(c: Context): Float = 32 * unit(c)

        @JvmStatic
        fun headlineSize(c: Context): Float = sp(c, T_HEADLINE)

        @JvmStatic
        fun sectionColor(c: Context, t: IntArray): Int = t[C_PRIMARY]

        @JvmStatic
        fun withAlpha(color: Int, alpha: Int): Int {
            return (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
        }

        /**
         * 0 极光黑（M3E 深紫）1 深灰（M3E 蓝）2 米黄（M3E 暖橙）3 白底（M3E 紫）
         * 角色顺序见 C_* 常量。
         */
        @JvmStatic
        fun theme(t: Int): IntArray = ThemePalette.theme(t)

        // M3E 字阶：小屏上仍保证标题/数字有表现力
        const val T_DISPLAY = 32f
        const val T_HEADLINE = 24f
        const val T_TITLE = 20f
        const val T_CARD = 16f
        const val T_BODY = 14f
        const val T_LABEL = 12f
        const val T_SMALL = 11f
        const val T_CAPTION = 10f

        // M3E 形状令牌
        const val R_XL = 28f
        const val R_CARD = 20f
        const val R_INNER = 5f
        const val R_SHEET = 28f
        /** Grouped List 组内间隙（unit 基准），与 5dp 内圆角配套使用。 */
        const val CARD_GROUP_GAP = 2.5f
        const val R_MEDIUM = 16f
        const val R_SMALL = 10f
        const val R_TINY = 8f
        const val R_PILL = 100f

        @JvmStatic
        fun themeName(t: Int): String = when (t) {
            1 -> "深灰"
            2 -> "米黄"
            3 -> "白底"
            4 -> "青瓷"
            else -> "极光黑"
        }

        private val SCROLL_FADE = Paint(Paint.ANTI_ALIAS_FLAG)
        private var fadeLeftShader: LinearGradient? = null
        private var fadeLeftBg = 0
        private var fadeLeftFrom = Float.NaN
        private var fadeLeftTo = Float.NaN
        private var fadeRightShader: LinearGradient? = null
        private var fadeRightBg = 0
        private var fadeRightFrom = Float.NaN
        private var fadeRightTo = Float.NaN
        private var scrollTopShader: LinearGradient? = null
        private var scrollTopBg = 0
        private var scrollTopAlpha = -1
        private var scrollTopFrom = Float.NaN
        private var scrollTopTo = Float.NaN
        private var scrollBottomShader: LinearGradient? = null
        private var scrollBottomBg = 0
        private var scrollBottomAlpha = -1
        private var scrollBottomFrom = Float.NaN
        private var scrollBottomTo = Float.NaN

        /** 顶部/底部滚动边缘渐隐（透明度遮罩，不是实时模糊），随滚动距离渐入。 */
        @JvmStatic
        fun drawScrollBlur(
            c: Canvas?, left: Float, top: Float, right: Float, bottom: Float,
            bg: Int, scroll: Float, maxScroll: Float, edge: Float,
        ) {
            if (edge <= 0 || bottom <= top) return
            val topA = if (scroll <= 0) 0f else Math.min(1f, scroll / edge)
            val bottomA = if (maxScroll <= 0 || scroll >= maxScroll - 0.5f) 0f else Math.min(1f, (maxScroll - scroll) / edge)
            if (topA > 0.01f) {
                val a = (255 * topA).toInt()
                val to = top + edge
                if (scrollTopShader == null || scrollTopBg != bg || scrollTopAlpha != a ||
                    scrollTopFrom != top || scrollTopTo != to
                ) {
                    scrollTopShader = LinearGradient(
                        0f, top, 0f, to,
                        intArrayOf(withAlpha(bg, a), withAlpha(bg, (a * 0.55f).toInt()), withAlpha(bg, 0)),
                        floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP,
                    )
                    scrollTopBg = bg
                    scrollTopAlpha = a
                    scrollTopFrom = top
                    scrollTopTo = to
                }
                SCROLL_FADE.setShader(scrollTopShader)
                c!!.drawRect(left, top, right, Math.min(bottom, to), SCROLL_FADE)
                SCROLL_FADE.setShader(null)
            }
            if (bottomA > 0.01f) {
                val a = (255 * bottomA).toInt()
                val from = bottom - edge
                if (scrollBottomShader == null || scrollBottomBg != bg || scrollBottomAlpha != a ||
                    scrollBottomFrom != from || scrollBottomTo != bottom
                ) {
                    scrollBottomShader = LinearGradient(
                        0f, from, 0f, bottom,
                        intArrayOf(withAlpha(bg, 0), withAlpha(bg, (a * 0.55f).toInt()), withAlpha(bg, a)),
                        floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP,
                    )
                    scrollBottomBg = bg
                    scrollBottomAlpha = a
                    scrollBottomFrom = from
                    scrollBottomTo = bottom
                }
                SCROLL_FADE.setShader(scrollBottomShader)
                c!!.drawRect(left, from, right, bottom, SCROLL_FADE)
                SCROLL_FADE.setShader(null)
            }
        }

        /** 横向 Tab 条两侧的渐隐提示；只覆盖条带高度，不改动触摸区域。 */
        @JvmStatic
        fun drawHorizontalFade(
            c: Canvas?,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            bg: Int,
            fadeLeft: Boolean,
            fadeRight: Boolean,
            edge: Float,
        ) {
            if (c == null || edge <= 0f || right <= left || bottom <= top) return
            val edgeWidth = Math.min(edge, (right - left) / 2f)
            if (fadeLeft) {
                val to = left + edgeWidth
                if (fadeLeftShader == null || fadeLeftBg != bg || fadeLeftFrom != left ||
                    fadeLeftTo != to
                ) {
                    fadeLeftShader = LinearGradient(
                        left, 0f, to, 0f,
                        intArrayOf(withAlpha(bg, 255), withAlpha(bg, 0)),
                        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
                    )
                    fadeLeftBg = bg
                    fadeLeftFrom = left
                    fadeLeftTo = to
                }
                SCROLL_FADE.setShader(fadeLeftShader)
                c.drawRect(left, top, to, bottom, SCROLL_FADE)
                SCROLL_FADE.setShader(null)
            }
            if (fadeRight) {
                val from = right - edgeWidth
                if (fadeRightShader == null || fadeRightBg != bg || fadeRightFrom != from ||
                    fadeRightTo != right
                ) {
                    fadeRightShader = LinearGradient(
                        from, 0f, right, 0f,
                        intArrayOf(withAlpha(bg, 0), withAlpha(bg, 255)),
                        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
                    )
                    fadeRightBg = bg
                    fadeRightFrom = from
                    fadeRightTo = right
                }
                SCROLL_FADE.setShader(fadeRightShader)
                c.drawRect(from, top, right, bottom, SCROLL_FADE)
                SCROLL_FADE.setShader(null)
            }
        }

        @JvmStatic
        fun scrollBlurEdge(c: Context): Float = 20f * unit(c)

        /** 统一卡片文本省略：超宽时截断并追加省略号，绝不越出给定宽度。 */
        @JvmStatic
        fun ellipsis(p: TextPaint?, text: CharSequence?, maxWidth: Float): String {
            if (text == null) return ""
            val s = text.toString()
            if (s.isEmpty() || maxWidth <= 0) return ""
            if (p!!.measureText(s) <= maxWidth) return s
            val e = "…"
            val ellipsisWidth = p.measureText(e)
            if (ellipsisWidth > maxWidth) return ""
            val available = maxWidth - ellipsisWidth
            // 二分查找可容纳的最大字符下标；循环内不截子串、不拼字符串。
            var low = 0
            var high = s.length
            while (low < high) {
                val mid = (low + high + 1) ushr 1
                if (p.measureText(s, 0, mid) <= available) low = mid else high = mid - 1
            }
            var n = low
            // 不把代理对从中间截断，否则会出现乱码/替代字符。
            if (n in 1 until s.length &&
                Character.isLowSurrogate(s[n]) && Character.isHighSurrogate(s[n - 1])
            ) {
                n--
            }
            return if (n <= 0) e else s.substring(0, n) + e
        }

        /** 字数文案：满 1 万用「万字」，满 1 亿用「亿字」，不足 1 万保留「字」。 */
        @JvmStatic
        fun wordCountLabel(count: Long): String {
            if (count <= 0) return "0 字"
            if (count >= 100_000_000L) return trimDecimal(count / 100_000_000.0, 2) + " 亿字"
            if (count >= 10_000L) return trimDecimal(count / 10_000.0, 1) + " 万字"
            return String.format(Locale.ROOT, "%,d 字", count)
        }

        private fun trimDecimal(value: Double, digits: Int): String {
            val text = String.format(Locale.ROOT, "%.${digits}f", value)
            return if ('.' in text) text.trimEnd('0').trimEnd('.') else text
        }

        /**
         * 规范化进度条：
         * 采用清晰、整洁的圆角胶囊进度条，端点平滑圆润，未读轨道为低饱和底色。
         */
        @Suppress("UNUSED_PARAMETER")
        @JvmStatic
        fun drawProgressBar(
            ctx: Context?, c: Canvas?, left: Float, top: Float, right: Float, bottom: Float,
            fraction: Float, trackColor: Int, progressColor: Int,
        ) {
            if (right <= left || bottom <= top) return
            val progress = Math.max(0f, Math.min(1f, fraction))
            val h = bottom - top
            val r = h / 2f
            val p = progressPaint

            // 1. 绘制底轨
            p.style = Paint.Style.FILL
            p.color = trackColor
            c!!.drawRoundRect(left, top, right, bottom, r, r, p)

            if (progress <= 0.001f) return

            // 2. 绘制进度
            val fillW = (right - left) * progress
            val fillRight = left + fillW
            p.color = progressColor
            c.drawRoundRect(left, top, fillRight, bottom, r, r, p)
        }

        /**
         * 统一分割线：一条低透明度、复用 [dividerPaint] 的单段细线。
         * 不再用五段实线模拟渐隐，也不再画中心微珠，避免每帧多出四段绘制。
         */
        @JvmStatic
        fun drawDivider(ctx: Context?, c: Canvas?, left: Float, y: Float, right: Float, color: Int) {
            if (right <= left) return
            val d = unit(ctx!!)
            val p = dividerPaint
            p.style = Paint.Style.STROKE
            p.strokeWidth = maxOf(1f, 0.8f * d)
            p.color = color
            c!!.drawLine(left, y, right, y, p)
        }
    }
}
