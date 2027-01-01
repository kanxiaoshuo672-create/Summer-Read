package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.data.ReadingDuration
import kotlin.math.roundToInt
import com.dsh.watchreader.Book
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import android.view.View.MeasureSpec
import com.dsh.watchreader.ui.BookmarkView
import com.dsh.watchreader.ui.CrownScrollAccelerator
import com.dsh.watchreader.ui.Haptics
import com.dsh.watchreader.ui.M3eControls
import com.dsh.watchreader.ui.M3eSwitchView
import com.dsh.watchreader.ui.SettingsView
import com.dsh.watchreader.ui.UiCard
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
import com.dsh.watchreader.ui.reader.ReaderMenuLayout
import com.dsh.watchreader.ui.reader.ReaderMenuSection
import github.summer_moon.dsh.R
import kotlin.math.abs
import kotlin.math.max

/** 长按阅读页打开的整页菜单。 */
internal open class ReaderMenuView(
    host: ScreenHost,
    private val reader: ReaderView,
    private val book: Book,
    initialAuto: Boolean,
) : Screen(host) {
    private companion object {
        const val SPEED = ReaderMenuSection.SPEED
        const val SETTINGS = ReaderMenuSection.SETTINGS
        const val LIBRARY = ReaderMenuSection.LIBRARY
        const val CROWN = ReaderMenuSection.CROWN
        const val ORIGIN = ReaderMenuSection.ORIGIN
        const val FONT_SIZE = ReaderMenuSection.FONT
        const val SEARCH = ReaderMenuSection.SEARCH
    }

    private var autoOn = initialAuto
    private val settingsModel = screenModel { host.settingsModel() }
    private val wordCountModel = screenModel { BookWordCountViewModel(host.catalog, reader.readingModel()) }
    internal val autoOnReturn get() = autoOn
    private val bookmarkCount = reader.bookmarkCount()

    private val head = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, Ui.T_TITLE)
        typeface = Ui.TITLE_FACE
    }
    private val row = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 14f)
        typeface = Ui.LABEL_FACE
    }
    private val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 11f)
        typeface = Ui.BODY_FACE
    }
    private val tiny = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 10f)
        typeface = Ui.BODY_FACE
    }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawRect = RectF()
    private val heroRect = RectF()

    private val layout = ReaderMenuLayout()
    private val rects get() = layout.rects
    private val hero get() = layout.hero
    private val speed get() = layout.speed
    private val crown get() = layout.crown
    private val font get() = layout.font
    private val actionButtons = mapOf(
        SETTINGS to addMaterialAction(
            SETTINGS, "${context.getString(R.string.settings)}与外观", Ui.C_SURFACE_LOW, Ui.C_ON_SURFACE,
        ),
        LIBRARY to addMaterialAction(
            LIBRARY,
            context.getString(if (host.readingFromLibrary) R.string.return_library else R.string.return_parent),
            Ui.C_SECONDARY_CONTAINER,
            Ui.C_ON_SECONDARY_CONTAINER,
        ),
    )

    /** 与设置页共用同一个 M3E 指示开关与几何；整行点按或直接点开关都切换自动滚动。 */
    private val autoSwitch: M3eSwitchView = M3eControls.toggle(
        host, context.getString(R.string.auto_scroll), initialAuto,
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
        val palette = Ui.palette(context)
        return M3eControls.button(host, title, View.OnClickListener { activate(type) }).apply {
            backgroundTintList = ColorStateList.valueOf(palette[background])
            setTextColor(palette[foreground])
            rippleColor = ColorStateList.valueOf(Ui.withAlpha(palette[foreground], 40))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(context, 14f))
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            insetLeft = 0
            insetRight = 0
            setPadding(Ui.dp(context, 8f).toInt(), 0, Ui.dp(context, 8f).toInt(), 0)
            isSoundEffectsEnabled = false
            addView(this, FrameLayout.LayoutParams(0, 0))
        }
    }

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w <= 0 || h <= 0) return
        val d = Ui.unit(context)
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
        // 与设置页完全同一套 52×44 几何，不再缩放绘制；开关右移 2 单位，
        // 左侧不再贴住行卡的文字区。
        M3eControls.placeSwitch(autoSwitch, autoSwitchBounds())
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

    /** 自动滚动行右侧的开关位置：与设置页同尺寸、同右侧留白。 */
    private fun autoSwitchBounds(): RectF {
        val r = rects[ReaderMenuSection.AUTO]
        return M3eControls.switchBounds(host, r.right, r.centerY(), Ui.unit(context))
    }

    private fun maxScroll(): Int = layout.maxScroll(height, Ui.unit(context))

    protected override fun onDraw(c: Canvas) {
        val colors = Ui.palette(context)
        c.drawColor(colors[Ui.C_BG])
        val d = Ui.unit(context)
        val title = "阅读菜单"
        head.color = colors[Ui.C_ON_SURFACE]
        c.drawText(
            title, (width - head.measureText(title)) / 2f,
            Ui.baseline(head.ascent(), head.descent(), 25 * d), head,
        )
        drawM3(c, colors, d)
    }

    protected override fun dispatchDraw(c: Canvas) {
        c.save()
        c.clipRect(0f, headerTop, width.toFloat(), height.toFloat())
        super.dispatchDraw(c)
        c.restore()
        Ui.drawScrollBlur(c, 0f, headerTop, width.toFloat(), height.toFloat(), Ui.palette(context)[Ui.C_BG],
            scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(context))
    }

    private fun drawM3(c: Canvas, colors: IntArray, d: Float) {
        c.save()
        c.clipRect(0f, headerTop, width.toFloat(), height.toFloat())
        val hy = hero.top - scroll
        layout.shift(hero, scroll, heroRect)
        card.color = colors[Ui.C_PRIMARY_CONTAINER]
        UiCard.draw(context, c, heroRect, card, colors[Ui.C_OUTLINE], d)
        c.save()
        Ui.clipSurface(context, c, heroRect, first = true, last = true)
        tiny.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        c.drawText(if (reader.readOnlyProgress) "书签预览" else "正在阅读", hero.left + 14 * d, hy + 17 * d, tiny)

        val duration = "已读 ${ReadingDuration.duration(reader.bookReadingSeconds())}"
        val durationX = hero.right - 14 * d - tiny.measureText(duration)
        c.drawText(duration, durationX, hy + 17 * d, tiny)

        row.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        row.textSize = Ui.sp(context, 15f)
        val chapter = book.chapterTitle(reader.chapterIndex())
        valuePaint.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        valuePaint.textSize = Ui.sp(context, 22f)
        val percent = reader.percentNow()
        val pct = "$percent%"
        val pctX = hero.right - 14 * d - valuePaint.measureText(pct)
        val chapterX = hero.left + 14 * d
        c.drawText(Ui.ellipsis(row, chapter, pctX - chapterX - 8 * d), chapterX, hy + 38 * d, row)
        c.drawText(pct, pctX, hy + 36 * d, valuePaint)
        valuePaint.textSize = Ui.sp(context, 11f)

        val barTop = hy + 50 * d
        val fill = colors[Ui.C_ON_PRIMARY_CONTAINER]
        Ui.drawProgressBar(context, c, hero.left + 14 * d, barTop, hero.right - 14 * d, barTop + 6 * d,
            percent / 100f, Ui.withAlpha(fill, 40), fill)

        wordCountModel.wordCount.value?.let { count ->
            tiny.color = Ui.withAlpha(colors[Ui.C_ON_PRIMARY_CONTAINER], 200)
            c.drawText("全书 ${Ui.wordCountLabel(count)}", hero.left + 14 * d, hy + 70 * d, tiny)
        }
        c.restore()

        if (reader.hasBookmarkOrigin()) drawM3Action(c, colors, shifted(rects[ORIGIN]), context.getString(R.string.return_bookmark_origin), false)
        drawM3Action(c, colors, shifted(rects[9]), "继续阅读", true)
        drawM3Small(c, colors, d, shifted(rects[6]), context.getString(R.string.previous_chapter), Ui.CHEVRON_LEFT)
        drawM3Small(c, colors, d, shifted(rects[7]), context.getString(R.string.next_chapter), Ui.CHEVRON_RIGHT)
        val volumes = book.volumeCount()
        val chapters = (book.chapterCount() - volumes).coerceAtLeast(0)
        val tocSubtitle = if (volumes > 0) "$volumes 卷 · $chapters 章" else "$chapters 章"
        drawM3Tile(c, colors, d, shifted(rects[0]), context.getString(R.string.toc), tocSubtitle)
        drawM3Tile(c, colors, d, shifted(rects[5]), context.getString(R.string.bookmarks), "$bookmarkCount 个书签")
        drawM3Action(c, colors, shifted(rects[SEARCH]), context.getString(R.string.book_search), false)
        drawM3Wide(c, colors, d, shifted(rects[1]), context.getString(R.string.auto_scroll), null)
        drawM3Stepper(c, colors, d, SPEED, "滚动速度")
        drawM3Stepper(c, colors, d, FONT_SIZE, context.getString(R.string.font_size))
        drawM3Stepper(c, colors, d, CROWN, context.getString(R.string.crown_sensitivity))
        drawPress(c, colors)
        c.restore()
    }

    /**
     * Canvas 行没有系统涟漪，按下时叠一层 primary 低透明度蒙版，
     * 和 MaterialButton 的涟漪/缩放保持同一种跟手感。滑动后立即撤掉。
     */
    private fun drawPress(c: Canvas, colors: IntArray) {
        if (downItem < 0 || dragged) return
        if (downItem == SETTINGS || downItem == LIBRARY) return
        val r: RectF = when {
            isStepper(downItem) && downDirection != 0 -> {
                val stepper = stepper(downItem)
                layout.shift(if (downDirection < 0) stepper.minus else stepper.plus, scroll, drawRect)
            }
            downItem in rects.indices -> layout.shift(rects[downItem], scroll, drawRect)
            else -> return
        }
        if (r.isEmpty) return
        pressedPaint.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 30)
        val pill = downItem == SEARCH || downItem == 6 || downItem == 7 ||
            downItem == ORIGIN || downItem == 9 || isStepper(downItem)
        val radius = if (pill) Ui.buttonRadius(context, r.height()) else Ui.cardRadius(context)
        c.drawRoundRect(r, radius, radius, pressedPaint)
    }

    private fun drawM3Tile(c: Canvas, colors: IntArray, d: Float, r: RectF, label: String, subtitle: String) {
        card.color = colors[Ui.C_SECONDARY_CONTAINER]
        UiCard.draw(context, c, r, card, colors[Ui.C_OUTLINE], d)
        row.color = colors[Ui.C_ON_SECONDARY_CONTAINER]
        row.textSize = Ui.sp(context, 14.5f)
        c.drawText(label, r.left + 10 * d, r.top + 24 * d, row)
        tiny.color = colors[Ui.C_ON_SECONDARY_CONTAINER]
        c.drawText(Ui.ellipsis(tiny, subtitle, r.width() - 20 * d), r.left + 10 * d, r.top + 43 * d, tiny)
    }

    private fun drawM3Wide(c: Canvas, colors: IntArray, d: Float, r: RectF, label: String, value: String?) {
        card.color = colors[Ui.C_SURFACE_LOW]
        UiCard.draw(context, c, r, card, colors[Ui.C_OUTLINE], d)
        row.color = colors[Ui.C_ON_SURFACE]
        row.textSize = Ui.sp(context, 14f)
        val textLeft = r.left + 14 * d
        val textRight = if (value == null) {
            r.right - (M3eControls.SWITCH_END_INSET + 6) * d - Ui.switchWidth(context)
        } else {
            speed.minus.left - 4 * d
        }
        val labelY = if (value == null) {
            Ui.baseline(row.ascent(), row.descent(), r.centerY())
        } else {
            r.top + 21 * d
        }
        c.drawText(Ui.ellipsis(row, label, textRight - textLeft), textLeft, labelY, row)
        if (value != null) {
            valuePaint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            valuePaint.textSize = Ui.sp(context, 11f)
            c.drawText(Ui.ellipsis(valuePaint, value, textRight - textLeft), textLeft, r.top + 40 * d, valuePaint)
        }
    }

    private fun drawM3Stepper(c: Canvas, colors: IntArray, d: Float, type: Int, label: String) {
        drawM3Wide(c, colors, d, shifted(rects[type]), label, stepperValue(type))
        valuePaint.textSize = Ui.sp(context, 17f)
        drawStepperButtons(c, stepper(type), colors[Ui.C_SECONDARY_CONTAINER], colors[Ui.C_ON_SECONDARY_CONTAINER])
        valuePaint.textSize = Ui.sp(context, 11f)
    }

    private fun drawStepperButtons(c: Canvas, stepper: ReaderMenuLayout.Stepper, background: Int, foreground: Int) {
        chip.color = background
        valuePaint.color = foreground
        var r = shifted(stepper.minus)
        val radius = Ui.buttonRadius(context, r.height())
        c.drawRoundRect(r, radius, radius, chip)
        c.drawText("−", r.centerX() - valuePaint.measureText("−") / 2f,
            Ui.baseline(valuePaint.ascent(), valuePaint.descent(), r.centerY()), valuePaint)
        r = shifted(stepper.plus)
        c.drawRoundRect(r, radius, radius, chip)
        c.drawText("+", r.centerX() - valuePaint.measureText("+") / 2f,
            Ui.baseline(valuePaint.ascent(), valuePaint.descent(), r.centerY()), valuePaint)
    }

    private fun drawM3Small(c: Canvas, colors: IntArray, d: Float, r: RectF, label: String, direction: Int) {
        card.color = colors[Ui.C_SURFACE_LOW]
        UiCard.draw(context, c, r, card, colors[Ui.C_OUTLINE], d)
        row.color = colors[Ui.C_ON_SURFACE]
        row.textSize = Ui.sp(context, 13.5f)
        val iconInset = 13 * d
        val iconSize = 3.4f * d
        val textLeft = if (direction == Ui.CHEVRON_LEFT) r.left + iconInset + iconSize + 4 * d else r.left + 8 * d
        val textRight = if (direction == Ui.CHEVRON_RIGHT) r.right - iconInset - iconSize - 4 * d else r.right - 8 * d
        val shown = Ui.ellipsis(row, label, (textRight - textLeft).coerceAtLeast(1f))
        val textWidth = row.measureText(shown)
        c.drawText(
            shown, (textLeft + textRight) / 2f - textWidth / 2f,
            Ui.baseline(row.ascent(), row.descent(), r.centerY()), row,
        )
        Ui.drawChevron(
            c,
            if (direction == Ui.CHEVRON_LEFT) r.left + iconInset else r.right - iconInset,
            r.centerY(), direction, row.color, iconSize, 1.6f * d,
        )
    }

    private fun drawM3Action(c: Canvas, colors: IntArray, r: RectF, label: String, primary: Boolean) {
        card.color = colors[if (primary) Ui.C_PRIMARY else Ui.C_SECONDARY_CONTAINER]
        val radius = Ui.buttonRadius(context, r.height())
        c.drawRoundRect(r, radius, radius, card)
        row.color = colors[if (primary) Ui.C_ON_PRIMARY else Ui.C_ON_SECONDARY_CONTAINER]
        row.textSize = Ui.sp(context, 14f)
        c.drawText(label, r.centerX() - row.measureText(label) / 2f,
            Ui.baseline(row.ascent(), row.descent(), r.centerY()), row)
    }

    private fun shifted(r: RectF): RectF = layout.shift(r, scroll, drawRect)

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
        invalidate()
    }

    private fun moveTouch(e: MotionEvent) {
        val dx = abs(e.x - downX)
        val dy = abs(e.y - downY)
        if (!dragged && max(dx, dy) > 8 * Ui.unit(context)) {
            dragged = true
            verticalDrag = dy >= dx
            invalidate()
        }
        if (dragged && verticalDrag) {
            setMenuScroll(downScroll + (downY - e.y) * host.settings.current.touchGain)
        }
    }

    private fun isTap(e: MotionEvent) = !dragged &&
        max(abs(e.x - downX), abs(e.y - downY)) <= Ui.dp(context, 8f) && indexAt(e.x, e.y) == downItem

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
            MotionEvent.ACTION_UP -> {
                val tap = isTap(e)
                resetTouch()
                invalidate()
                !tap
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                resetTouch()
                invalidate()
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
                        Haptics.tick(context)
                        invalidate()
                    } else if (downItem >= 0) {
                        activate(downItem)
                    }
                }
                resetTouch()
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                resetTouch()
                invalidate()
            }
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
            SEARCH -> BookSearchDialog.show(host, reader)
            ORIGIN -> {
                if (!reader.hasBookmarkOrigin()) return
                reader.returnToBookmarkOrigin()
                Haptics.click(context)
                host.setScreen(reader)
            }
            1 -> setAuto(!autoOn)
            0 -> leave {
                val callback = TocView.Callback { chapter, offset ->
                    reader.openChapter(chapter, offset)
                    host.setScreen(reader)
                }
                val scrubCallback = TocView.Callback { chapter, offset ->
                    reader.openChapterWithOrigin(chapter, offset)
                    host.setScreen(reader)
                }
                host.setScreen(
                    TocView(host, book, reader.chapterIndex(), callback, reader, scrubCallback),
                )
            }
            SETTINGS, FONT_SIZE -> leave {
                host.setScreen(SettingsView(host, Runnable { host.setScreen(reader) }))
            }
            5 -> leave {
                host.setScreen(BookmarkView(host, reader, book, Runnable { host.setScreen(reader) }))
            }
            6 -> leave {
                reader.menuPrevChapter()
                Haptics.click(context)
                host.setScreen(reader)
            }
            7 -> leave {
                reader.menuNextChapter()
                Haptics.click(context)
                host.setScreen(reader)
            }
            LIBRARY -> leave { reader.leaveToLibrary() }
            9 -> onBack()
        }
    }

    /** 自动滚动开关的唯一状态入口：画布行和 Material 开关都走这里。 */
    private fun setAuto(on: Boolean) {
        autoOn = on
        if (autoSwitch.isChecked != on) autoSwitch.isChecked = on
        Haptics.click(context)
        invalidate()
    }

    private fun leave(action: () -> Unit) {
        reader.setAutoOnReturn(autoOn)
        action()
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll.toFloat()
    override fun listFlingMaxScroll() = maxScroll()
    override fun setListFlingScroll(value: Int) {
        setMenuScroll(value.toFloat())
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var value = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        setMenuScroll(
            scroll - Ui.dp(
                context,
                crownScroll.stepDp(host.settings.current.crownScrollDp(value), e.eventTime),
            ),
        )
        return true
    }

    override fun handleKey(code: Int): Boolean {
        val step = (48 * Ui.unit(context)).toInt()
        when (code) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT, KeyEvent.KEYCODE_DPAD_DOWN -> setMenuScroll((scroll + step).toFloat())
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS, KeyEvent.KEYCODE_DPAD_UP -> setMenuScroll((scroll - step).toFloat())
            else -> return false
        }
        return true
    }

    override fun onBack(): Boolean {
        leave { host.setScreen(reader) }
        return true
    }
}
