package com.dsh.watchreader.ui

import kotlin.math.roundToInt
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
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
import github.summer_moon.dsh.R
import kotlin.math.abs

/** Two-page guide. The content scrolls independently of the page actions. */
internal open class OnboardingView(host: ScreenHost, private val done: Runnable?) : Screen(host) {
    private val shape = Paint(Paint.ANTI_ALIAS_FLAG)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val actionLabel = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val panel = RectF()
    private val next = RectF()
    private val skip = RectF()
    private val choices = arrayOf(RectF(), RectF())
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val d = Ui.unit(context)
    private var page = 0
    private var active = false
    private var dragged = false
    private var vertical = false
    private var finished = false
    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0f
    private var scroll = 0f
    private var maxScroll = 0f
    private var radius = 0f
    private var intro: StaticLayout? = null
    private var note: StaticLayout? = null
    private val names = arrayOfNulls<StaticLayout>(choices.size)
    private val descriptions = arrayOfNulls<StaticLayout>(choices.size)
    private var introY = 0f
    private var noteY = 0f
    private val nextButton = createAction(nextText(), ::advance)
    private val skipButton = createAction(context.getString(R.string.skip), ::finish)

    init {
        title.typeface = Ui.TITLE_FACE
        title.textSize = 20 * d
        actionLabel.typeface = Ui.LABEL_FACE
        label.typeface = Ui.LABEL_FACE
        label.textSize = 12 * d
        body.typeface = Ui.BODY_FACE
        body.textSize = 11 * d
    }

    private fun nextText(): String = context.getString(if (page == HEADINGS.lastIndex) R.string.start_reading else R.string.next_page)

    private fun fitLabel(paint: TextPaint, text: String, preferred: Float, maxWidth: Float, maxHeight: Float) {
        paint.textSize = preferred
        val fit = Math.min(maxWidth / paint.measureText(text), maxHeight / (paint.descent() - paint.ascent()))
        if (fit < 1f) paint.textSize = preferred * fit
    }

    private fun wrap(text: String, paint: TextPaint, width: Float): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, Math.max(1, width.toInt()))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        layoutPage()
    }

    private fun layoutPage() {
        if (width == 0 || height == 0) return
        val cx = width / 2f
        val cy = height / 2f
        radius = Ui.roundScreenRadius(width.toFloat(), height.toFloat())
        // Each corner lies inside the circle: .84² + .49² < 1 and .60² + .76² < 1.
        panel.set(cx - .84f * radius, cy - .49f * radius, cx + .84f * radius, cy + .38f * radius)
        val outer = .60f * radius
        val top = cy + .44f * radius
        val bottom = cy + .76f * radius
        skip.set(cx - outer, top, cx - outer * .26f, bottom)
        next.set(skip.right + .04f * radius, top, cx + outer, bottom)
        // The title band ends at ±.80 radii vertically, leaving a 1.20-radius chord.
        fitLabel(title, context.getString(HEADINGS[page]), 20 * d, 1.16f * radius, .28f * radius)
        val inset = 6 * d
        val left = panel.left + inset
        val width = panel.right - inset - left
        val introduction = wrap(context.getString(INTRO[page]), label, width)
        intro = introduction
        introY = panel.top + inset
        var y = introY + introduction.height + 3 * d
        val (first, second) = when (page) {
            0 -> arrayOf("手机传书", "文件夹导入") to arrayOf("扫码上传 TXT / EPUB", "选择手表本地文件")
            else -> arrayOf("轻点屏幕", "长按正文") to arrayOf("翻页", "目录 / 设置")
        }
        val columns = width >= 124 * d
        val itemWidth = if (columns) (width - 4 * d) / 2 else width
        var rowBottom = y
        for (i in choices.indices) {
            val x = if (columns) left + i * (itemWidth + 4 * d) else left
            val name = wrap(first[i], label, itemWidth - 10 * d)
            val description = wrap(second[i], body, itemWidth - 10 * d)
            names[i] = name
            descriptions[i] = description
            val height = name.height + description.height + 8 * d
            choices[i].set(x, y, x + itemWidth, y + height)
            rowBottom = Math.max(rowBottom, y + height)
            if (!columns) y = rowBottom + 3 * d
        }
        noteY = rowBottom + 4 * d
        note = if (page == HEADINGS.lastIndex) wrap("滑动或转表冠滚动 · 设置调字体", body, width) else null
        maxScroll = Math.max(0f, noteY + (note?.height ?: 0) + inset - panel.bottom)
        scroll = Math.min(scroll, maxScroll)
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
            this@OnboardingView.addView(this, FrameLayout.LayoutParams(0, 0))
        }

    private fun updateActions() {
        val palette = Ui.palette(context)
        styleAction(nextButton, nextText(), next, palette[Ui.C_PRIMARY], palette[Ui.C_ON_PRIMARY])
        styleAction(skipButton, context.getString(R.string.skip), skip, Color.TRANSPARENT, palette[Ui.C_ON_SURFACE_VARIANT])
    }

    private fun styleAction(button: MaterialButton, text: String, bounds: RectF, background: Int, foreground: Int) {
        button.text = text
        button.backgroundTintList = ColorStateList.valueOf(background)
        button.setTextColor(foreground)
        button.rippleColor = ColorStateList.valueOf(Ui.withAlpha(foreground, 40))
        fitLabel(actionLabel, text, 12 * d, bounds.width() * .88f, bounds.height() * .48f)
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, actionLabel.textSize)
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
            MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY)
        )
        button.layout(left, top, right, bottom)
    }

    private fun textBlock(c: Canvas, block: StaticLayout, x: Float, y: Float) {
        c.save()
        c.translate(x, y)
        block.draw(c)
        c.restore()
    }

    private fun centered(c: Canvas, text: String, paint: TextPaint, cx: Float, cy: Float) {
        c.drawText(text, cx - paint.measureText(text) / 2f, cy - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    protected override fun onDraw(c: Canvas) {
        val t = Ui.palette(context)
        c.drawColor(t[Ui.C_BG])
        val introduction = intro ?: return
        val cx = width / 2f
        val cy = height / 2f
        title.color = t[Ui.C_ON_SURFACE]
        centered(c, context.getString(HEADINGS[page]), title, cx, cy - .66f * radius)
        shape.color = t[Ui.C_SURFACE]
        c.drawRoundRect(panel, 12 * d, 12 * d, shape)
        c.save()
        c.clipRect(panel)
        c.translate(0f, -scroll)
        label.color = t[Ui.C_ON_SURFACE]
        textBlock(c, introduction, panel.left + 6 * d, introY)
        shape.color = t[Ui.C_SECONDARY_CONTAINER]
        label.color = t[Ui.C_ON_SECONDARY_CONTAINER]
        body.color = t[Ui.C_ON_SECONDARY_CONTAINER]
        for (i in choices.indices) {
            val r = choices[i]
            c.drawRoundRect(r, 12 * d, 12 * d, shape)
            val name = names[i]!!
            textBlock(c, name, r.left + 5 * d, r.top + 4 * d)
            textBlock(c, descriptions[i]!!, r.left + 5 * d, r.top + 4 * d + name.height)
        }
        body.color = t[Ui.C_ON_SURFACE_VARIANT]
        note?.let { textBlock(c, it, panel.left + 6 * d, noteY) }
        c.restore()
        if (maxScroll > 0) {
            val thumb = panel.height() * panel.height() / (panel.height() + maxScroll)
            val y = panel.top + (panel.height() - thumb) * scroll / maxScroll
            shape.color = t[Ui.C_OUTLINE]
            c.drawRoundRect(panel.right - 2 * d, y, panel.right, y + thumb, d, d, shape)
        }
        val progressY = cy + .85f * radius
        for (i in HEADINGS.indices) {
            shape.color = t[if (i == page) Ui.C_PRIMARY else Ui.C_OUTLINE]
            val x = cx + (i - HEADINGS.lastIndex / 2f) * 8 * d
            c.drawCircle(x, progressY, (if (i == page) 3 else 2) * d, shape)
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
        if (!dragged && Math.max(abs(dx), abs(dy)) > slop) {
            dragged = true
            vertical = abs(dy) >= abs(dx)
        }
        if (dragged && vertical) setScroll(downScroll - dy)
    }

    private fun setScroll(value: Float) {
        scroll = Math.max(0f, Math.min(maxScroll, value))
        invalidate()
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (actionAt(e.x, e.y) != null) beginGesture(e.x, e.y)
            MotionEvent.ACTION_MOVE -> if (active && Math.max(abs(e.x - downX), abs(e.y - downY)) > slop) {
                move(e.x, e.y)
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                active = false
                return true
            }
            MotionEvent.ACTION_UP -> if (active) {
                val outsideAction = actionAt(e.x, e.y) !== actionAt(downX, downY)
                val beyondSlop = Math.max(abs(e.x - downX), abs(e.y - downY)) > slop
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
                if (dragged && !vertical && abs(dx) > Math.max(2f * slop, .22f * radius) && abs(dx) > abs(y - downY) * 1.4f) {
                    changePage(page + if (dx < 0) 1 else -1)
                }
            }
        }
        return true
    }

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL || maxScroll <= 0) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        val step = Ui.dp(context, host.settings.current.crownScrollDp(delta))
        setScroll(scroll - step)
        return true
    }

    private fun advance() {
        if (page == HEADINGS.lastIndex) finish() else changePage(page + 1)
    }

    private fun changePage(index: Int) {
        if (index !in HEADINGS.indices) return
        page = index
        scroll = 0f
        layoutPage()
    }

    private fun finish() {
        if (finished) return
        finished = true
        done?.run()
    }

    override fun onBack(): Boolean {
        if (page > 0) changePage(page - 1) else finish()
        return true
    }

    private companion object {
        val HEADINGS = intArrayOf(R.string.guide_import, R.string.guide_read)
        val INTRO = intArrayOf(R.string.guide_shelf, R.string.guide_gestures)
    }
}
