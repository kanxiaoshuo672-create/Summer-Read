package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import com.dsh.watchreader.viewmodel.BookDetailsViewModel
import java.util.Locale
import kotlin.math.abs

/** Full book identity, laid out once and scrolled together with its actions. */
internal open class BookMenuView(host: ScreenHost, internal val name: String) : Screen(host) {
    private val head = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val info = RectF()
    private val openButton = RectF()
    private val collectionButton = RectF()
    private val pinButton = RectF()
    private val deleteButton = RectF()
    private val backButton = RectF()
    private var titleLayout: StaticLayout? = null
    private var fileLayout: StaticLayout? = null
    private var fullTitle: String
    private var titleLabel = "书名"
    private var d = 0f
    private var listTop = 0f
    private var listBottom = 0f
    private var titleY = 0f
    private var fileY = 0f
    private var metaY = 0f
    private var infoTextInset = 0f
    private var scroll = 0f
    private var contentBottom = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var moved = false
    private var armed = false
    private var armedAt = 0L
    private val model = screenModel { BookDetailsViewModel(host.catalog, host.collections, name) }

    init {
        val dot = name.lastIndexOf('.')
        fullTitle = if (dot > 0) name.substring(0, dot) else name
        head.typeface = Ui.TITLE_FACE
        text.typeface = Ui.BODY_FACE
        small.typeface = Ui.LABEL_FACE
    }

    protected override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        renderState(model.state) { state ->
            state.epubTitle?.let {
                fullTitle = it
                titleLabel = "EPUB 书名"
            }
            layoutContent()
            invalidate()
        }
        model.load()
    }

    protected override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutContent()
    }

    private fun wrap(value: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(value, 0, value.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(2 * d, 1.08f)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()

    private fun layoutContent() {
        if (width <= 0) return
        d = Math.min(Ui.unit(context), height / Ui.DESIGN_WIDTH)
        listTop = 52 * d
        listBottom = height - 34 * d
        head.textSize = Ui.sp(context, Ui.T_TITLE)
        text.textSize = 13 * d
        small.textSize = 10.5f * d
        val side = UiCard.screenSideInset(d)
        val buttonHeight = UiCard.Style.REGULAR.minHeight * d
        val buttonStep = buttonHeight + 8 * d
        infoTextInset = Math.max(
            side + 12 * d,
            Ui.roundScreenInset(width.toFloat(), height.toFloat(), listTop, 4 * d),
        )
        val textWidth = Math.max(1, (width - 2 * infoTextInset).toInt())
        val title = wrap(fullTitle, text, textWidth)
        titleLayout = title
        val filename = wrap(name, text, textWidth)
        fileLayout = filename
        titleY = listTop + 32 * d
        fileY = titleY + title.height + 32 * d
        metaY = fileY + filename.height + 24 * d
        info.set(side, listTop, width - side, metaY + 14 * d)
        var y = info.bottom + 10 * d
        openButton.set(side, y, width - side, y + buttonHeight)
        y += buttonStep
        collectionButton.set(side, y, width - side, y + buttonHeight)
        y += buttonStep
        pinButton.set(side, y, width - side, y + buttonHeight)
        y += buttonStep
        backButton.set(side, y, width - side, y + buttonHeight)
        y += buttonStep
        deleteButton.set(side, y, width - side, y + buttonHeight)
        contentBottom = deleteButton.bottom + 8 * d
        scroll = Math.min(scroll, maxScroll())
    }

    private fun maxScroll(): Float = Math.max(0f, contentBottom - listBottom)

    private fun scrollByAmount(amount: Float) {
        scroll = Math.max(0f, Math.min(maxScroll(), scroll + amount))
        armed = false
        invalidate()
    }

    protected override fun onDraw(c: Canvas) {
        val t = Ui.palette(context)
        c.drawColor(t[Ui.C_BG])
        head.color = t[Ui.C_ON_SURFACE]
        text.color = t[Ui.C_ON_SURFACE]
        small.color = t[Ui.C_ON_SURFACE_VARIANT]
        val heading = "书籍详情"
        val headingX = (width - head.measureText(heading)) / 2
        c.drawText(
            heading, headingX,
            Ui.baseline(head.ascent(), head.descent(), 25 * d), head,
        )
        val title = titleLayout ?: return
        c.save()
        c.clipRect(0f, listTop, width.toFloat(), listBottom)
        c.translate(0f, -scroll)
        paint.color = Ui.cardHighColor(context, t)
        UiCard.draw(context, c, info, paint, t[Ui.C_OUTLINE], d)
        c.save()
        Ui.clipSurface(context, c, info, first = true, last = true)
        val x = if (infoTextInset > 0f) infoTextInset else info.left + 12 * d
        c.drawText(titleLabel, x, titleY - 10 * d, small)
        drawLayout(c, title, x, titleY)
        fileLayout?.let { file ->
            c.drawText("完整文件名", x, fileY - 10 * d, small)
            drawLayout(c, file, x, fileY)
        }
        val format = if (name.lowercase(Locale.ROOT).endsWith(".epub")) "EPUB" else "TXT"
        val state = model.state.value
        val size = String.format(Locale.ROOT, "%.1f MB", state.size / 1048576.0)
        val meta = StringBuilder("$format · $size")
        val words = state.wordCount
        if (words != null) {
            meta.append(" · ").append(Ui.wordCountLabel(words))
        } else if (state.wordCountPending) {
            meta.append(" · 统计中…")
        }
        if (state.seconds > 0) meta.append(" · 已读 ").append(ReadingDuration.duration(state.seconds))
        state.collectionName?.let { meta.append(" · 合集「").append(it).append("」") }
        c.drawText(Ui.ellipsis(small, meta, width - 2 * x), x, metaY, small)
        c.restore()
        drawButton(c, openButton, "打开阅读", t[Ui.C_PRIMARY], t[Ui.C_ON_PRIMARY])
        drawButton(
            c,
            collectionButton,
            "归入合集",
            t[Ui.C_SECONDARY_CONTAINER],
            t[Ui.C_ON_SECONDARY_CONTAINER],
        )
        drawButton(
            c, pinButton,
            if (state.pinned) "取消置顶" else "置顶书架",
            t[Ui.C_PRIMARY_CONTAINER], t[Ui.C_ON_PRIMARY_CONTAINER],
        )
        drawButton(c, backButton, "返回书架", t[Ui.C_SECONDARY_CONTAINER], t[Ui.C_ON_SECONDARY_CONTAINER])
        drawButton(
            c, deleteButton,
            if (armed) "再点一次删除" else "删除书籍",
            if (armed) Ui.withAlpha(t[Ui.C_ERROR], 34) else Ui.cardLowColor(context, t),
            t[Ui.C_ERROR],
            stroke = if (armed) t[Ui.C_ERROR] else t[Ui.C_OUTLINE],
        )
        c.restore()
        Ui.drawScrollBlur(c, 0f, listTop, width.toFloat(), listBottom, t[Ui.C_BG], scroll, maxScroll(), Ui.scrollBlurEdge(context))
    }

    private fun drawLayout(c: Canvas, layout: StaticLayout, x: Float, y: Float) {
        c.save()
        c.translate(x, y)
        layout.draw(c)
        c.restore()
    }

    private fun drawButton(
        c: Canvas,
        bounds: RectF,
        label: String,
        bg: Int,
        fg: Int,
        stroke: Int = Ui.palette(context)[Ui.C_OUTLINE],
    ) {
        paint.color = bg
        UiCard.draw(context, c, bounds, paint, stroke, d)
        c.save()
        Ui.clipSurface(context, c, bounds, first = true, last = true)
        small.color = fg
        val baseline = Ui.baseline(small.ascent(), small.descent(), bounds.centerY())
        c.drawText(label, bounds.centerX() - small.measureText(label) / 2, baseline, small)
        c.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                lastY = downY
                moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.y - downY) > 8 * d || abs(e.x - downX) > 8 * d) moved = true
                if (moved) scrollByAmount((lastY - e.y) * host.settings.current.touchGain)
                lastY = e.y
            }
            MotionEvent.ACTION_CANCEL -> {
                moved = true
                armed = false
            }
            MotionEvent.ACTION_UP -> {
                if (moved || e.y < listTop || e.y > listBottom) return true
                val y = e.y + scroll
                when {
                    openButton.contains(e.x, y) -> host.openBookFrom(name, -1, 0) {
                        host.setScreen(BookMenuView(host, name))
                    }
                    collectionButton.contains(e.x, y) -> host.setScreen(CollectionPickerView(host, name))
                    pinButton.contains(e.x, y) -> togglePin()
                    backButton.contains(e.x, y) -> return onBack()
                    deleteButton.contains(e.x, y) -> confirmDelete()
                    else -> {
                        armed = false
                        invalidate()
                    }
                }
            }
        }
        return true
    }

    private fun togglePin() {
        val ok = model.togglePin()
        if (ok) {
            Haptics.click(context)
        } else {
            Toast.makeText(context, "置顶状态保存失败", Toast.LENGTH_SHORT).show()
        }
        invalidate()
    }

    private fun confirmDelete() {
        val now = SystemClock.uptimeMillis()
        if (!armed || now - armedAt > 4000L) {
            armed = true
            armedAt = now
            Haptics.warning(context)
            invalidate()
        } else if (model.delete()) {
            Haptics.success(context)
            host.showLibrary()
        } else {
            armed = false
            Toast.makeText(context, "删除失败", Toast.LENGTH_SHORT).show()
            invalidate()
        }
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll
    override fun listFlingMaxScroll() = maxScroll().toInt()
    override fun setListFlingScroll(value: Int) {
        scroll = value.toFloat().coerceIn(0f, maxScroll())
        armed = false
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        scrollByAmount(-Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(delta), e.eventTime)))
        return true
    }

    override fun handleKey(code: Int): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_NAVIGATE_NEXT -> scrollByAmount(40 * d)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_NAVIGATE_PREVIOUS -> scrollByAmount(-40 * d)
            else -> return false
        }
        return true
    }

    override fun onBack(): Boolean {
        host.showLibrary()
        return true
    }
}
