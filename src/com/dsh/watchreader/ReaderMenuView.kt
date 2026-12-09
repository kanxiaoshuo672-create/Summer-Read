package com.dsh.watchreader

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.dsh.watchreader.viewmodel.BookWordCountViewModel
import com.dsh.watchreader.viewmodel.SettingsViewModel
import github.summer_moon.dsh.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** 长按阅读页打开的整页菜单。 */
open class ReaderMenuView(
    a: MainActivity,
    private val reader: ReaderView,
    private val book: Book,
    initialAuto: Boolean,
) : Screen(a) {
    private companion object {
        const val SPEED = 2
        const val SETTINGS = 4
        const val LIBRARY = 8
        const val CROWN = 10
        const val ORIGIN = 11
        const val FONT_SIZE = 12
        const val SEARCH = 13
    }

    private var autoOn = initialAuto
    private val settingsModel = screenModel { SettingsViewModel(a.settings) }
    private val wordCountModel = screenModel { BookWordCountViewModel(a.repository.catalog, book) }
    internal val autoOnReturn get() = autoOn
    private val bookmarkCount = reader.bookmarkCount()

    private val head = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.headlineSize(a)
        typeface = Ui.TITLE_FACE
    }
    private val row = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(a, 14f)
        typeface = Ui.LABEL_FACE
    }
    private val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(a, 11f)
        typeface = Ui.BODY_FACE
    }
    private val tiny = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(a, 9.5f)
        typeface = Ui.BODY_FACE
    }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)

    private val rects = Array(SEARCH + 1) { RectF() }
    private val hero = RectF()
    private val speed = Stepper()
    private val crown = Stepper()
    private val font = Stepper()
    private val actionButtons = mapOf(
        SETTINGS to addMaterialAction(
            SETTINGS, "${a.getString(R.string.settings)}与外观", Ui.C_SURFACE_LOW, Ui.C_ON_SURFACE,
        ),
        LIBRARY to addMaterialAction(
            LIBRARY, a.getString(R.string.return_library), Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER,
        ),
    )

    private class Stepper(val minus: RectF = RectF(), val plus: RectF = RectF())

    private var headerTop = 0f
    private var contentHeight = 0f
    private var scroll = 0
    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0
    private var verticalDrag = false
    private var downItem = -1
    private var downDirection = 0
    private var dragged = false

    private fun addMaterialAction(type: Int, title: String, background: Int, foreground: Int): View {
        val palette = Ui.palette(act)
        return M3eControls.button(act, title, View.OnClickListener { activate(type) }).apply {
            backgroundTintList = ColorStateList.valueOf(palette[background])
            setTextColor(palette[foreground])
            rippleColor = ColorStateList.valueOf(Ui.withAlpha(palette[foreground], 40))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(act, 14f))
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            insetLeft = 0
            insetRight = 0
            setPadding(Ui.dp(act, 8f).toInt(), 0, Ui.dp(act, 8f).toInt(), 0)
            isSoundEffectsEnabled = false
            addView(this, FrameLayout.LayoutParams(0, 0))
        }
    }

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w <= 0 || h <= 0) return
        val d = Ui.unit(act)
        headerTop = 42 * d
        layoutM3(d)
        scroll = scroll.coerceIn(0, maxScroll())
    }

    protected override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        renderState(wordCountModel.wordCount) { invalidate() }
    }

    protected override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        for ((type, button) in actionButtons) {
            val bounds = rects[type]
            val x = bounds.left.roundToInt()
            val y = bounds.top.roundToInt()
            val w = (bounds.right.roundToInt() - x).coerceAtLeast(0)
            val h = (bounds.bottom.roundToInt() - y).coerceAtLeast(0)
            button.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            button.layout(x, y, x + w, y + h)
        }
        updateActionPositions()
    }

    private fun updateActionPositions() {
        for ((_, button) in actionButtons) {
            button.translationY = -scroll.toFloat()
            button.visibility = if (button.bottom - scroll > headerTop && button.top - scroll < height) VISIBLE else INVISIBLE
        }
    }

    private fun layoutM3(d: Float) {
        val gap = 8 * d
        val left = 16 * d
        val right = width - left
        hero.set(left, 48 * d, right, 124 * d)
        var y = hero.bottom + 7 * d
        if (reader.hasBookmarkOrigin()) y = addRow(ORIGIN, left, right, y, 44 * d, gap)

        y = addRow(9, left, right, y, 46 * d, gap)
        val half = (right - left - gap) / 2f
        rects[6].set(left, y, left + half, y + 44 * d)
        y = addRow(7, left + half + gap, right, y, 44 * d, gap)
        rects[0].set(left, y, left + half, y + 54 * d)
        y = addRow(5, left + half + gap, right, y, 54 * d, gap)
        y = addRow(SEARCH, left, right, y, 44 * d, 10 * d)

        y = addRow(1, left, right, y, 48 * d, 7 * d)
        y = addRow(SPEED, left, right, y, 52 * d, 10 * d)
        y = addRow(FONT_SIZE, left, right, y, 52 * d, 7 * d)
        y = addRow(SETTINGS, left, right, y, 44 * d, 7 * d)
        y = addRow(CROWN, left, right, y, 52 * d, 7 * d)
        layoutSteppers(d)
        y = addRow(LIBRARY, left, right, y, 42 * d, 0f)
        contentHeight = y + max(24 * d, height * .14f)
    }

    private fun layoutSteppers(d: Float) {
        val size = 30 * d
        for (type in listOf(SPEED, FONT_SIZE, CROWN)) {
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

    private fun maxScroll() = max(0f, contentHeight - height + 10 * Ui.unit(act)).toInt()

    protected override fun onDraw(c: Canvas) {
        val colors = Ui.palette(act)
        c.drawColor(colors[Ui.C_BG])
        val d = Ui.unit(act)
        val title = "阅读菜单"
        head.color = colors[Ui.C_ON_SURFACE]
        c.drawText(title, (width - head.measureText(title)) / 2f, 34 * d, head)
        drawM3(c, colors, d)
    }

    protected override fun dispatchDraw(c: Canvas) {
        c.save()
        c.clipRect(0f, headerTop, width.toFloat(), height.toFloat())
        super.dispatchDraw(c)
        c.restore()
        Ui.drawScrollBlur(c, 0f, headerTop, width.toFloat(), height.toFloat(), Ui.palette(act)[Ui.C_BG],
            scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(act))
    }

    private fun drawM3(c: Canvas, colors: IntArray, d: Float) {
        c.save()
        c.clipRect(0f, headerTop, width.toFloat(), height.toFloat())
        val hy = hero.top - scroll
        card.color = colors[Ui.C_PRIMARY_CONTAINER]
        c.drawRoundRect(hero.left, hy, hero.right, hy + hero.height(), Ui.xlRadius(act), Ui.xlRadius(act), card)
        tiny.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        c.drawText("正在阅读", hero.left + 14 * d, hy + 17 * d, tiny)

        val duration = "已读 ${Prefs.duration(reader.bookReadingSeconds())}"
        val durationX = hero.right - 14 * d - tiny.measureText(duration)
        c.drawText(duration, durationX, hy + 17 * d, tiny)

        row.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        row.textSize = Ui.sp(act, 15f)
        val chapter = book.chapterTitle(reader.chapterIndex())
        valuePaint.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        valuePaint.textSize = Ui.sp(act, 22f)
        val percent = reader.percentNow()
        val pct = "$percent%"
        val pctX = hero.right - 14 * d - valuePaint.measureText(pct)
        val chapterX = hero.left + 14 * d
        c.drawText(Ui.ellipsis(row, chapter, pctX - chapterX - 8 * d), chapterX, hy + 38 * d, row)
        c.drawText(pct, pctX, hy + 36 * d, valuePaint)
        valuePaint.textSize = Ui.sp(act, 11f)

        val barTop = hy + 50 * d
        val fill = colors[Ui.C_ON_PRIMARY_CONTAINER]
        Ui.drawProgressBar(act, c, hero.left + 14 * d, barTop, hero.right - 14 * d, barTop + 6 * d,
            percent / 100f, Ui.withAlpha(fill, 40), fill)

        wordCountModel.wordCount.value?.let { count ->
            tiny.color = Ui.withAlpha(colors[Ui.C_ON_PRIMARY_CONTAINER], 200)
            c.drawText("全书 ${Ui.wordCountLabel(count)}", hero.left + 14 * d, hy + 70 * d, tiny)
        }

        if (reader.hasBookmarkOrigin()) drawM3Action(c, colors, shifted(rects[ORIGIN]), act.getString(R.string.return_bookmark_origin), false)
        drawM3Action(c, colors, shifted(rects[9]), "继续阅读", true)
        drawM3Small(c, colors, d, shifted(rects[6]), act.getString(R.string.previous_chapter), "‹")
        drawM3Small(c, colors, d, shifted(rects[7]), act.getString(R.string.next_chapter), "›")
        drawM3Tile(c, colors, d, shifted(rects[0]), act.getString(R.string.toc), "${book.chapterCount()} 章")
        drawM3Tile(c, colors, d, shifted(rects[5]), act.getString(R.string.bookmarks), "$bookmarkCount 个书签")
        drawM3Action(c, colors, shifted(rects[SEARCH]), act.getString(R.string.book_search), false)
        drawM3Wide(c, colors, d, shifted(rects[1]), act.getString(R.string.auto_scroll), null)
        drawM3Stepper(c, colors, d, SPEED, "滚动速度")
        drawM3Stepper(c, colors, d, FONT_SIZE, act.getString(R.string.font_size))
        drawM3Stepper(c, colors, d, CROWN, act.getString(R.string.crown_sensitivity))
        c.restore()
    }

    private fun drawM3Tile(c: Canvas, colors: IntArray, d: Float, r: RectF, label: String, subtitle: String) {
        card.color = colors[Ui.C_SECONDARY_CONTAINER]
        c.drawRoundRect(r, Ui.cardRadius(act), Ui.cardRadius(act), card)
        row.color = colors[Ui.C_ON_SECONDARY_CONTAINER]
        row.textSize = Ui.sp(act, 14.5f)
        c.drawText(label, r.left + 10 * d, r.top + 24 * d, row)
        tiny.color = colors[Ui.C_ON_SECONDARY_CONTAINER]
        c.drawText(Ui.ellipsis(tiny, subtitle, r.width() - 20 * d), r.left + 10 * d, r.top + 43 * d, tiny)
    }

    private fun drawM3Wide(c: Canvas, colors: IntArray, d: Float, r: RectF, label: String, value: String?) {
        card.color = colors[Ui.C_SURFACE_LOW]
        c.drawRoundRect(r, Ui.cardRadius(act), Ui.cardRadius(act), card)
        row.color = colors[Ui.C_ON_SURFACE]
        row.textSize = Ui.sp(act, 14f)
        val textLeft = r.left + 14 * d
        val textRight = if (value == null) r.right - 18 * d - Ui.switchWidth(act) else speed.minus.left - 4 * d
        val labelY = if (value == null) r.centerY() + row.textSize * .35f else r.top + 21 * d
        c.drawText(Ui.ellipsis(row, label, textRight - textLeft), textLeft, labelY, row)
        if (value == null) {
            drawAutoSwitch(c, r, d)
        } else {
            valuePaint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            valuePaint.textSize = Ui.sp(act, 11f)
            c.drawText(Ui.ellipsis(valuePaint, value, textRight - textLeft), textLeft, r.top + 40 * d, valuePaint)
        }
    }

    private fun drawAutoSwitch(c: Canvas, r: RectF, d: Float) {
        val sw = Ui.switchWidth(act)
        val sh = Ui.switchHeight(act)
        val sx = r.right - 14 * d - sw
        val sy = r.centerY() - sh / 2f
        Ui.drawSwitch(act, c, RectF(sx, sy, sx + sw, sy + sh), accent, autoOn)
    }

    private fun drawM3Stepper(c: Canvas, colors: IntArray, d: Float, type: Int, label: String) {
        drawM3Wide(c, colors, d, shifted(rects[type]), label, stepperValue(type))
        valuePaint.textSize = Ui.sp(act, 17f)
        drawStepperButtons(c, stepper(type), colors[Ui.C_SECONDARY_CONTAINER], colors[Ui.C_ON_SECONDARY_CONTAINER])
        valuePaint.textSize = Ui.sp(act, 11f)
    }

    private fun drawStepperButtons(c: Canvas, stepper: Stepper, background: Int, foreground: Int) {
        val minus = shifted(stepper.minus)
        val plus = shifted(stepper.plus)
        val radius = Ui.buttonRadius(act, minus.height())
        chip.color = background
        c.drawRoundRect(minus, radius, radius, chip)
        c.drawRoundRect(plus, radius, radius, chip)
        valuePaint.color = foreground
        c.drawText("−", minus.centerX() - valuePaint.measureText("−") / 2f,
            minus.centerY() + valuePaint.textSize * .35f, valuePaint)
        c.drawText("+", plus.centerX() - valuePaint.measureText("+") / 2f,
            plus.centerY() + valuePaint.textSize * .35f, valuePaint)
    }

    private fun drawM3Small(c: Canvas, colors: IntArray, d: Float, r: RectF, label: String, arrow: String) {
        card.color = colors[Ui.C_SURFACE_LOW]
        c.drawRoundRect(r, Ui.cardRadius(act), Ui.cardRadius(act), card)
        row.color = colors[Ui.C_ON_SURFACE]
        row.textSize = Ui.sp(act, 13.5f)
        val shown = Ui.ellipsis(row, "$arrow $label", r.width() - 16 * d)
        c.drawText(shown, r.centerX() - row.measureText(shown) / 2f,
            r.centerY() + row.textSize * .35f, row)
    }

    private fun drawM3Action(c: Canvas, colors: IntArray, r: RectF, label: String, primary: Boolean) {
        card.color = colors[if (primary) Ui.C_PRIMARY else Ui.C_SECONDARY_CONTAINER]
        val radius = Ui.buttonRadius(act, r.height())
        c.drawRoundRect(r, radius, radius, card)
        row.color = colors[if (primary) Ui.C_ON_PRIMARY else Ui.C_ON_SECONDARY_CONTAINER]
        row.textSize = Ui.sp(act, 14f)
        c.drawText(label, r.centerX() - row.measureText(label) / 2f,
            r.centerY() + row.textSize * .35f, row)
    }

    private fun shifted(r: RectF) = RectF(r.left, r.top - scroll, r.right, r.bottom - scroll)

    private fun isStepper(type: Int) = type == SPEED || type == FONT_SIZE || type == CROWN

    private fun stepper(type: Int) = when (type) {
        SPEED -> speed
        FONT_SIZE -> font
        else -> crown
    }

    private fun stepperValue(type: Int) = when (type) {
        SPEED -> "${settingsModel.current.autoSpeed} px/s"
        FONT_SIZE -> "${settingsModel.current.fontSize} pt"
        else -> "${settingsModel.current.crownSensitivity}%"
    }

    private fun indexAt(x: Float, y: Float): Int {
        if (y < headerTop || y >= height) return -1
        return rects.indexOfFirst { it.contains(x, y + scroll) }
    }

    private fun stepperAt(type: Int, x: Float, y: Float): Int {
        val stepper = stepper(type)
        return when {
            stepper.minus.contains(x, y + scroll) -> -1
            stepper.plus.contains(x, y + scroll) -> 1
            else -> 0
        }
    }

    private fun startTouch(e: MotionEvent) {
        downX = e.x
        downY = e.y
        downScroll = scroll
        dragged = false
        downItem = indexAt(e.x, e.y)
        downDirection = if (isStepper(downItem)) stepperAt(downItem, e.x, e.y) else 0
    }

    private fun moveTouch(e: MotionEvent) {
        val dx = abs(e.x - downX)
        val dy = abs(e.y - downY)
        if (!dragged && max(dx, dy) > 8 * Ui.unit(act)) {
            dragged = true
            verticalDrag = dy >= dx
        }
        if (dragged && verticalDrag) {
            setMenuScroll(downScroll + (downY - e.y) * act.settings.current.touchGain)
        }
    }

    private fun isTap(e: MotionEvent) = !dragged &&
        max(abs(e.x - downX), abs(e.y - downY)) <= Ui.dp(act, 8f) && indexAt(e.x, e.y) == downItem

    private fun resetTouch() {
        downItem = -1
        downDirection = 0
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        return when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startTouch(e)
                e.y < headerTop || super.onInterceptTouchEvent(e)
            }
            MotionEvent.ACTION_MOVE -> {
                moveTouch(e)
                dragged
            }
            MotionEvent.ACTION_UP -> !isTap(e)
            MotionEvent.ACTION_POINTER_DOWN -> {
                resetTouch()
                true
            }
            else -> super.onInterceptTouchEvent(e)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> startTouch(e)
            MotionEvent.ACTION_MOVE -> moveTouch(e)
            MotionEvent.ACTION_UP -> {
                if (isTap(e)) {
                    if (downDirection != 0 && downDirection == stepperAt(downItem, e.x, e.y)) {
                        when (downItem) {
                            SPEED -> settingsModel.adjustAutoSpeed(downDirection)
                            FONT_SIZE -> settingsModel.adjustMenuFont(downDirection)
                            else -> settingsModel.adjustCrownSensitivity(downDirection)
                        }
                        Haptics.tick(act)
                        invalidate()
                    } else if (downItem >= 0) {
                        activate(downItem)
                    }
                }
                resetTouch()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> resetTouch()
        }
        return true
    }

    private fun setMenuScroll(position: Float) {
        scroll = position.coerceIn(0f, maxScroll().toFloat()).toInt()
        updateActionPositions()
        invalidate()
    }

    private fun activate(type: Int) {
        when (type) {
            SEARCH -> BookSearchDialog.show(act, reader, book)
            ORIGIN -> {
                reader.returnToBookmarkOrigin()
                Haptics.click(act)
                act.setScreen(reader)
            }
            1 -> {
                autoOn = !autoOn
                Haptics.click(act)
                invalidate()
            }
            0 -> leave {
                val callback = TocView.Callback { chapter ->
                    reader.openChapter(chapter)
                    act.setScreen(reader)
                }
                act.setScreen(TocView(act, book, reader.chapterIndex(), callback, reader))
            }
            SETTINGS, FONT_SIZE -> leave {
                act.setScreen(SettingsView(act, Runnable { act.setScreen(reader) }))
            }
            5 -> leave {
                act.setScreen(BookmarkView(act, reader, book, Runnable { act.setScreen(reader) }))
            }
            6 -> leave {
                reader.menuPrevChapter()
                Haptics.click(act)
                act.setScreen(reader)
            }
            7 -> leave {
                reader.menuNextChapter()
                Haptics.click(act)
                act.setScreen(reader)
            }
            LIBRARY -> leave { reader.leaveToLibrary() }
            9 -> onBack()
        }
    }

    private fun leave(action: () -> Unit) {
        reader.setAutoOnReturn(autoOn)
        action()
    }

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var value = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        setMenuScroll(scroll - Ui.dp(act, act.settings.current.crownScrollDp(value)))
        return true
    }

    override fun handleKey(code: Int): Boolean {
        val step = (48 * Ui.unit(act)).toInt()
        when (code) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT, KeyEvent.KEYCODE_DPAD_DOWN -> setMenuScroll((scroll + step).toFloat())
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS, KeyEvent.KEYCODE_DPAD_UP -> setMenuScroll((scroll - step).toFloat())
            else -> return false
        }
        return true
    }

    override fun onBack(): Boolean {
        leave { act.setScreen(reader) }
        return true
    }
}
