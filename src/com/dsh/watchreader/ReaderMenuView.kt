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
import com.google.android.material.materialswitch.MaterialSwitch
import com.dsh.watchreader.viewmodel.BookWordCountViewModel
import com.dsh.watchreader.ui.reader.ReaderMenuLayout
import com.dsh.watchreader.ui.reader.ReaderMenuSection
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
        const val SPEED = ReaderMenuSection.SPEED
        const val SETTINGS = ReaderMenuSection.SETTINGS
        const val LIBRARY = ReaderMenuSection.LIBRARY
        const val CROWN = ReaderMenuSection.CROWN
        const val ORIGIN = ReaderMenuSection.ORIGIN
        const val FONT_SIZE = ReaderMenuSection.FONT
        const val SEARCH = ReaderMenuSection.SEARCH

        /**
         * 菜单行只有 48 单位高，套用设置页的 52×44 开关会几乎顶满整行、贴住行卡圆角，
         * 看起来像被行边和圆屏遮住。这里按比例收一档再往行内让出一点。
         */
        const val AUTO_SWITCH_SCALE = 0.8f
        const val AUTO_SWITCH_INSET = 16f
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
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)

    private val layout = ReaderMenuLayout()
    private val rects get() = layout.rects
    private val hero get() = layout.hero
    private val speed get() = layout.speed
    private val crown get() = layout.crown
    private val font get() = layout.font
    private val actionButtons = mapOf(
        SETTINGS to addMaterialAction(
            SETTINGS, "${a.getString(R.string.settings)}与外观", Ui.C_SURFACE_LOW, Ui.C_ON_SURFACE,
        ),
        LIBRARY to addMaterialAction(
            LIBRARY, a.getString(R.string.return_library), Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER,
        ),
    )

    /** 与设置页共用同一个 M3E 指示开关；整行点按或直接点开关都切换自动滚动。 */
    private val autoSwitch: MaterialSwitch = M3eControls.toggle(
        a, a.getString(R.string.auto_scroll), initialAuto,
    ) { setAuto(!autoOn) }.apply {
        // 阅读页一直只有震动反馈，开关不额外放提示音。
        isSoundEffectsEnabled = false
        addView(this, FrameLayout.LayoutParams(0, 0))
    }

    private var headerTop = 0f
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
        layout.layout(w, h, d, reader.hasBookmarkOrigin())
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
        val toggle = autoSwitchBounds()
        val tx = toggle.left.roundToInt()
        val ty = toggle.top.roundToInt()
        val tw = (toggle.right.roundToInt() - tx).coerceAtLeast(0)
        val th = (toggle.bottom.roundToInt() - ty).coerceAtLeast(0)
        autoSwitch.measure(
            MeasureSpec.makeMeasureSpec(tw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(th, MeasureSpec.EXACTLY),
        )
        autoSwitch.layout(tx, ty, tx + tw, ty + th)
        // 只缩绘制和触摸范围，布局仍按 MaterialSwitch 原生 52×44 占位，
        // 轨道和拇指按原尺寸画完再整体缩放，圆角不会糊。
        autoSwitch.pivotX = tw.toFloat()
        autoSwitch.pivotY = th / 2f
        autoSwitch.scaleX = AUTO_SWITCH_SCALE
        autoSwitch.scaleY = AUTO_SWITCH_SCALE
        updateActionPositions()
    }

    private fun updateActionPositions() {
        for ((_, button) in actionButtons) {
            button.translationY = -scroll.toFloat()
            button.visibility = if (button.bottom - scroll > headerTop && button.top - scroll < height) VISIBLE else INVISIBLE
        }
        autoSwitch.translationY = -scroll.toFloat()
        autoSwitch.visibility =
            if (autoSwitch.bottom - scroll > headerTop && autoSwitch.top - scroll < height) VISIBLE else INVISIBLE
    }

    /** 自动滚动行右侧的开关位置：占位仍是设置页开关的 52×44，绘制时按比例缩小。 */
    private fun autoSwitchBounds(): RectF {
        val r = rects[ReaderMenuSection.AUTO]
        val d = Ui.unit(act)
        val width = Ui.switchWidth(act)
        val height = maxOf(Ui.switchHeight(act), 44 * d)
        val right = r.right - AUTO_SWITCH_INSET * d
        return RectF(right - width, r.centerY() - height / 2, right, r.centerY() + height / 2)
    }

    /** 开关收一档后实际占用的宽度：文字让位和行内排版都按这个算。 */
    private fun shownSwitchWidth(): Float = Ui.switchWidth(act) * AUTO_SWITCH_SCALE

    private fun maxScroll(): Int = layout.maxScroll(height, Ui.unit(act))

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

        val duration = "已读 ${ReadingDuration.duration(reader.bookReadingSeconds())}"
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
        val textRight = if (value == null) {
            r.right - (AUTO_SWITCH_INSET + 6) * d - shownSwitchWidth()
        } else {
            speed.minus.left - 4 * d
        }
        val labelY = if (value == null) r.centerY() + row.textSize * .35f else r.top + 21 * d
        c.drawText(Ui.ellipsis(row, label, textRight - textLeft), textLeft, labelY, row)
        if (value != null) {
            valuePaint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            valuePaint.textSize = Ui.sp(act, 11f)
            c.drawText(Ui.ellipsis(valuePaint, value, textRight - textLeft), textLeft, r.top + 40 * d, valuePaint)
        }
    }

    private fun drawM3Stepper(c: Canvas, colors: IntArray, d: Float, type: Int, label: String) {
        drawM3Wide(c, colors, d, shifted(rects[type]), label, stepperValue(type))
        valuePaint.textSize = Ui.sp(act, 17f)
        drawStepperButtons(c, stepper(type), colors[Ui.C_SECONDARY_CONTAINER], colors[Ui.C_ON_SECONDARY_CONTAINER])
        valuePaint.textSize = Ui.sp(act, 11f)
    }

    private fun drawStepperButtons(c: Canvas, stepper: ReaderMenuLayout.Stepper, background: Int, foreground: Int) {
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

    private fun shifted(r: RectF): RectF = layout.shifted(r, scroll)

    private fun isStepper(type: Int) = layout.isStepper(type)

    private fun stepper(type: Int) = layout.stepper(type)

    private fun stepperValue(type: Int) = when (type) {
        SPEED -> "${settingsModel.current.autoSpeed} px/s"
        FONT_SIZE -> "${settingsModel.current.fontSize} pt"
        else -> "${settingsModel.current.crownSensitivity}%"
    }

    private fun indexAt(x: Float, y: Float): Int =
        layout.indexAt(x, y, scroll, headerTop, height)

    private fun stepperAt(type: Int, x: Float, y: Float): Int =
        layout.stepperAt(type, x, y, scroll)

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
            1 -> setAuto(!autoOn)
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

    /** 自动滚动开关的唯一状态入口：画布行和 Material 开关都走这里。 */
    private fun setAuto(on: Boolean) {
        autoOn = on
        if (autoSwitch.isChecked != on) autoSwitch.isChecked = on
        Haptics.click(act)
        invalidate()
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
