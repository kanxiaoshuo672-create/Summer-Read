package com.dsh.watchreader.ui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.library.LibraryGeometry
import github.summer_moon.dsh.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 四页新手引导：自定义 Canvas 绘制，保留左右滑动切页、上下滑动/表冠滚动和
 * 独立的底部操作区。
 *
 * 页面文案、几何和分页状态在 [OnboardingModel]；这里只负责布局、绘制和触摸。
 * 首次启动与设置页重新查看的完成状态由外部回调区分，本类不读写引导完成字段。
 */
internal open class OnboardingView(
    host: ScreenHost,
    private val done: Runnable?,
    internal val revisit: Boolean = false,
) : Screen(host) {
    private val d = Ui.unit(context)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val pages = OnboardingContent.pages
    private val pager = OnboardingPager(pages.size)

    private val shape = Paint(Paint.ANTI_ALIAS_FLAG)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.TITLE_FACE
        textAlign = Paint.Align.CENTER
    }
    private val subtitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.LABEL_FACE
        textAlign = Paint.Align.CENTER
    }
    private val actionLabel = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.LABEL_FACE }
    private val cardTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.LABEL_FACE }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val note = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val panel = RectF()
    private val next = RectF()
    private val skip = RectF()
    private val cardBounds = Array(OnboardingContent.maxCards) { RectF() }
    private val cardTitles = arrayOfNulls<StaticLayout>(OnboardingContent.maxCards)
    private val cardBodies = arrayOfNulls<StaticLayout>(OnboardingContent.maxCards)

    private var frame: OnboardingFrame? = null
    private var titleText = ""
    private var subtitleText = ""
    private var noteLayout: StaticLayout? = null
    private var noteY = 0f
    private var maxScroll = 0f
    private var cardCount = 0
    private var active = false
    private var dragged = false
    private var vertical = false
    private var finished = false
    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0f

    private val cardRadius = Ui.innerCardRadius(context)
    private val page get() = pages[pager.page]
    private val scroll get() = pager.scroll

    private val nextButton = createAction(nextText(), ::advance)
    private val skipButton = createAction(context.getString(R.string.skip), ::finish)

    init {
        title.textSize = 19 * d
        subtitle.textSize = 10.5f * d
        actionLabel.textSize = 12 * d
        cardTitle.textSize = 12 * d
        body.textSize = 10.5f * d
        note.textSize = 10 * d
    }

    private fun nextText(): String = context.getString(
        if (pager.page == pages.lastIndex) R.string.start_reading else R.string.next_page,
    )

    private fun fitLabel(paint: TextPaint, text: String, preferred: Float, maxWidth: Float, maxHeight: Float) {
        paint.textSize = preferred
        if (text.isEmpty() || maxWidth <= 0f || maxHeight <= 0f) return
        val widthFit = maxWidth / max(1f, paint.measureText(text))
        val heightFit = maxHeight / max(1f, paint.descent() - paint.ascent())
        val fit = min(widthFit, heightFit)
        if (fit < 1f) paint.textSize = preferred * fit
    }

    /**
     * 各页共用同一个标题/副标题字号：按最长的一页取缩放比例，避免翻页时字号跳动。
     * 只在尺寸变化时测量，onDraw 不参与。
     */
    private fun fitShared(paint: TextPaint, preferred: Float, maxWidth: Float, maxHeight: Float, titles: Boolean) {
        paint.textSize = preferred
        if (maxWidth <= 0f || maxHeight <= 0f) return
        var fit = min(1f, maxHeight / max(1f, paint.descent() - paint.ascent()))
        for (item in pages) {
            val text = context.getString(if (titles) item.titleRes else item.subtitleRes)
            if (text.isNotEmpty()) fit = min(fit, maxWidth / max(1f, paint.measureText(text)))
        }
        if (fit < 1f) paint.textSize = preferred * fit
    }

    private fun wrap(
        text: String,
        paint: TextPaint,
        width: Float,
        align: Layout.Alignment,
        lineHeight: Float = 1.05f,
    ): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, width.toInt()))
            .setAlignment(align)
            .setIncludePad(false)
            .setLineSpacing(0f, lineHeight)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        layoutPage()
    }

    /**
     * 只在尺寸或页码变化时执行。onDraw 不创建 StaticLayout/Paint，
     * 也不重新测量文字。
     */
    private fun layoutPage() {
        if (width == 0 || height == 0) return
        val f = OnboardingGeometry.frameFor(width.toFloat(), height.toFloat())
        frame = f
        panel.set(f.panel.left, f.panel.top, f.panel.right, f.panel.bottom)
        skip.set(f.skip.left, f.skip.top, f.skip.right, f.skip.bottom)
        next.set(f.next.left, f.next.top, f.next.right, f.next.bottom)

        titleText = context.getString(page.titleRes)
        subtitleText = context.getString(page.subtitleRes)
        fitShared(title, 19 * d, f.titleMaxWidth, f.titleMaxHeight, titles = true)
        fitShared(subtitle, 10.5f * d, f.subtitleMaxWidth, f.subtitleMaxHeight, titles = false)

        val inset = 4 * d
        val cardPad = 6 * d
        val verticalPad = 5 * d
        val cardGap = 6 * d
        val noteGap = 5 * d
        // 引导卡片同样按圆屏弦宽收边，避免高卡片在面板上下弧边处被裁掉。
        val band = LibraryGeometry.bandInset(
            width, height, f.panel.top, f.panel.bottom, f.panel.top, f.panel.bottom, d,
        )
        val cardLeft = max(f.panel.left + inset, band)
        val cardRight = min(f.panel.right - inset, width.toFloat() - band)
        val cardWidth = max(1f, cardRight - cardLeft)
        val textWidth = max(1f, cardWidth - 2 * cardPad)
        var y = f.panel.top + inset
        cardCount = page.cards.size
        for (i in 0 until cardCount) {
            val card = page.cards[i]
            val heading = wrap(
                context.getString(card.titleRes), cardTitle, textWidth,
                Layout.Alignment.ALIGN_NORMAL, 1.06f,
            )
            val description = wrap(
                context.getString(card.bodyRes), body, textWidth,
                Layout.Alignment.ALIGN_NORMAL, 1.14f,
            )
            cardTitles[i] = heading
            cardBodies[i] = description
            val textHeight = (heading.height + description.height).toFloat()
            val height = maxOf(textHeight + 2 * verticalPad, UiCard.Style.REGULAR.minHeight * d)
            cardBounds[i].set(cardLeft, y, cardLeft + cardWidth, y + height)
            y += height + cardGap
        }
        noteY = y - cardGap + noteGap
        val explanation = wrap(
            context.getString(page.noteRes), note, cardWidth,
            Layout.Alignment.ALIGN_CENTER, 1.18f,
        )
        noteLayout = explanation
        maxScroll = max(0f, noteY + explanation.height + inset - f.panel.bottom)
        pager.clampScroll(maxScroll)
        updateActions()
        invalidate()
    }

    private fun createAction(text: String, action: () -> Unit): MaterialButton =
        M3eControls.button(host, text, View.OnClickListener { action() }).apply {
            insetTop = 0
            insetBottom = 0
            includeFontPadding = false
            setSingleLine()
            setPadding(0, 0, 0, 0)
            minimumHeight = 0
            minWidth = 0
            this@OnboardingView.addView(this, FrameLayout.LayoutParams(0, 0))
        }

    private fun updateActions() {
        val palette = Ui.palette(context)
        styleAction(nextButton, nextText(), next, palette[Ui.C_PRIMARY], palette[Ui.C_ON_PRIMARY])
        styleAction(
            skipButton,
            context.getString(R.string.skip),
            skip,
            Color.TRANSPARENT,
            palette[Ui.C_ON_SURFACE_VARIANT],
        )
    }

    private fun styleAction(button: MaterialButton, text: String, bounds: RectF, background: Int, foreground: Int) {
        button.text = text
        button.typeface = Ui.LABEL_FACE
        button.backgroundTintList = ColorStateList.valueOf(background)
        button.setTextColor(foreground)
        button.rippleColor = ColorStateList.valueOf(Ui.withAlpha(foreground, 40))
        button.cornerRadius = max(0, (bounds.height() / 2f).roundToInt())
        fitLabel(actionLabel, text, 12 * d, bounds.width() * .88f, bounds.height() * .46f)
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, actionLabel.textSize)
        button.isEnabled = !finished
    }

    protected override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        layoutAction(nextButton, next)
        layoutAction(skipButton, skip)
    }

    private fun layoutAction(button: MaterialButton, bounds: RectF) {
        val left = bounds.left.roundToInt()
        val top = bounds.top.roundToInt()
        val right = bounds.right.roundToInt()
        val bottom = bounds.bottom.roundToInt()
        button.measure(
            MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY),
        )
        button.layout(left, top, right, bottom)
    }

    private fun textBlock(c: Canvas, block: StaticLayout, x: Float, y: Float) {
        c.save()
        c.translate(x, y)
        block.draw(c)
        c.restore()
    }

    private fun centered(c: Canvas, text: String, paint: TextPaint, cx: Float, centerY: Float) {
        c.drawText(text, cx, Ui.baseline(paint.ascent(), paint.descent(), centerY), paint)
    }

    protected override fun onDraw(c: Canvas) {
        val colors = Ui.palette(context)
        c.drawColor(colors[Ui.C_BG])
        val f = frame ?: return
        val cx = f.width / 2f

        title.color = colors[Ui.C_ON_SURFACE]
        centered(c, titleText, title, cx, f.titleCenterY)
        subtitle.color = colors[Ui.C_ON_SURFACE_VARIANT]
        centered(c, subtitleText, subtitle, cx, f.subtitleCenterY)

        // 外层不再画容器/描边，只保留不可见的裁剪区；卡片直接浮在页面背景上。
        c.save()
        c.clipRect(panel)
        c.translate(0f, -scroll)
        val inset = 4 * d
        val cardPad = 6 * d
        val cardTextColor = colors[Ui.C_ON_SECONDARY_CONTAINER]
        for (i in 0 until cardCount) {
            val bounds = cardBounds[i]
            shape.color = colors[Ui.C_SECONDARY_CONTAINER]
            UiCard.draw(context, c, bounds, shape, colors[Ui.C_OUTLINE], d)
            c.save()
            Ui.clipSurface(context, c, bounds, first = true, last = true)
            val heading = cardTitles[i]
            val description = cardBodies[i]
            if (heading != null && description != null) {
                val textHeight = (heading.height + description.height).toFloat()
                val textTop = bounds.top + (bounds.height() - textHeight) / 2f
                val textLeft = bounds.left + cardPad
                cardTitle.color = cardTextColor
                textBlock(c, heading, textLeft, textTop)
                body.color = cardTextColor
                textBlock(c, description, textLeft, textTop + heading.height)
            }
            c.restore()
        }
        noteLayout?.let {
            note.color = colors[Ui.C_ON_SURFACE_VARIANT]
            textBlock(c, it, panel.left + inset, noteY)
        }
        c.restore()

        if (maxScroll > 0f) {
            val thumb = max(8 * d, panel.height() * panel.height() / (panel.height() + maxScroll))
            val y = panel.top + (panel.height() - thumb) * scroll / maxScroll
            val band = LibraryGeometry.bandInset(
                width, height, panel.top, panel.bottom, panel.top, panel.bottom, d,
            )
            val barRight = minOf(panel.right, width - band)
            shape.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 170)
            c.drawRoundRect(barRight - 2.5f * d, y, barRight - .5f * d, y + thumb, d, d, shape)
        }

        for (i in pages.indices) {
            val selected = i == pager.page
            shape.color = colors[if (selected) Ui.C_PRIMARY else Ui.C_OUTLINE]
            val x = cx + (i - pages.lastIndex / 2f) * 9 * d
            c.drawCircle(x, f.progressY, (if (selected) 3 else 2) * d, shape)
        }
    }

    private fun actionAt(x: Float, y: Float): RectF? = when {
        next.contains(x, y) -> next
        skip.contains(x, y) -> skip
        else -> null
    }

    private fun beginGesture(x: Float, y: Float) {
        downX = x
        downY = y
        downScroll = scroll
        active = true
        dragged = false
        vertical = false
    }

    private fun move(x: Float, y: Float) {
        val dx = x - downX
        val dy = y - downY
        if (!dragged && max(abs(dx), abs(dy)) > slop) {
            dragged = true
            vertical = abs(dy) >= abs(dx)
        }
        if (dragged && vertical) setScroll(downScroll - dy)
    }

    private fun setScroll(value: Float) {
        if (pager.setScroll(value, maxScroll)) invalidate()
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (actionAt(e.x, e.y) != null) beginGesture(e.x, e.y)
            MotionEvent.ACTION_MOVE -> if (active && max(abs(e.x - downX), abs(e.y - downY)) > slop) {
                move(e.x, e.y)
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                active = false
                return true
            }
            MotionEvent.ACTION_UP -> if (active) {
                val outsideAction = actionAt(e.x, e.y) !== actionAt(downX, downY)
                val beyondSlop = max(abs(e.x - downX), abs(e.y - downY)) > slop
                if (outsideAction || beyondSlop) {
                    onTouchEvent(e)
                    return true
                }
                active = false
            }
        }
        return super.onInterceptTouchEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginGesture(x, y)
            MotionEvent.ACTION_MOVE -> if (active) move(x, y)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> active = false
            MotionEvent.ACTION_UP -> {
                if (!active) return true
                active = false
                move(x, y)
                val dx = x - downX
                if (dragged && !vertical && abs(dx) > max(2f * slop, .22f * pagerRadius()) &&
                    abs(dx) > abs(y - downY) * 1.4f
                ) {
                    changePage(pager.page + if (dx < 0) 1 else -1)
                }
            }
        }
        return true
    }

    private fun pagerRadius(): Float = frame?.radius ?: 0f

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll
    override fun listFlingMaxScroll() = maxScroll.toInt()
    override fun setListFlingScroll(value: Int) {
        setScroll(value.toFloat())
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL || maxScroll <= 0f) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        val step = Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(delta), e.eventTime))
        setScroll(scroll - step)
        return true
    }

    private fun advance() {
        if (finished) return
        if (pager.page == pages.lastIndex) finish() else changePage(pager.page + 1)
    }

    private fun changePage(index: Int) {
        if (pager.goTo(index)) layoutPage()
    }

    private fun finish() {
        if (finished) return
        finished = true
        nextButton.isEnabled = false
        skipButton.isEnabled = false
        done?.run()
    }

    override fun onBack(): Boolean {
        if (finished) return true
        if (pager.page > 0) {
            changePage(pager.page - 1)
        } else {
            finish()
        }
        return true
    }

    /** 左右滑动由引导页自己处理，避免圆屏边缘返回手势抢先退出引导。 */
    override fun swipeBackEnabled(): Boolean = false
}
