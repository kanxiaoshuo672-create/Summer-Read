package com.dsh.watchreader

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.viewmodel.LibraryViewModel
import com.dsh.watchreader.viewmodel.title
import github.summer_moon.dsh.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** 书架：顶栏搜索、书签、统计、设置和导入，书卡带阅读进度。 */
open class LibraryView(a: MainActivity) : Screen(a) {
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val item = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val action = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val value = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.LABEL_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val pinRect = RectF()
    private val deleteRect = RectF()
    private val emptyRect = RectF()
    private val tabRects = Array(TABS.size) { RectF() }

    private val model = screenModel { LibraryViewModel(a.repository.catalog, a.repository.shelf, a.repository.stats) }
    private val all get() = model.state.value.all
    private val books get() = model.state.value.books
    private val wordCounts get() = model.state.value.wordCounts
    private val searchQuery get() = model.state.value.query
    private val handler = Handler(Looper.getMainLooper())
    private val rowH = 98 * Ui.unit(a)
    private val listTop = 83 * Ui.unit(a)
    private var listBottom = 0f
    private var scroll = 0
    private var tabScroll = 0f
    private var tabMax = 0f
    private var tabLeft = 0f
    private var tabRight = 0f
    private var downX = 0f
    private var downY = 0f
    private var downIndex = -1
    private var dragged = false
    private var horizontal = false
    private var downInTabs = false
    private var longPress: Runnable? = null
    private var emptyButton: MaterialButton? = null
    private var emptyButtonGesture = false

    private var shelfDialog: Dialog? = null
    private var deleteArmed: String? = null
    private var laidOutBooks: List<String>? = null
    private var laidOutQuery: String? = null
    private val clearDelete = Runnable {
        deleteArmed = null
        invalidate()
    }

    private fun renderShelf(state: LibraryViewModel.State) {
        // 字数在后台陆续补齐时会反复刷新，此时不能重置滚动位置。
        val names = state.books.map { it.name }
        if (names != laidOutBooks || state.query != laidOutQuery) {
            val anchor = state.books.indexOfFirst { it.name == act.libraryAnchor }
            scroll = when {
                state.query.isNotEmpty() || state.books.isEmpty() -> 0
                anchor >= 0 -> ((anchor + act.libraryAnchorFraction) * rowH).roundToInt()
                else -> act.libraryScroll
            }
            laidOutBooks = names
            laidOutQuery = state.query
        }
        clampScroll()
        updateEmptyButton()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        model.refresh()
        renderState(model.state, ::renderShelf)
    }

    protected override fun onSizeChanged(w: Int, h: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(w, h, oldWidth, oldHeight)
        listBottom = h - Ui.dp(act, 16f)
        clampScroll()
    }

    private fun updateEmptyButton() {
        if (books.isNotEmpty()) {
            emptyButton?.visibility = View.GONE
            return
        }
        val label = emptyActionLabel()
        val button = emptyButton ?: M3eControls.button(act, label, View.OnClickListener {
            activateEmptyAction()
        }).apply {
            insetTop = 0
            insetBottom = 0
            includeFontPadding = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, 0)
            this@LibraryView.addView(this, FrameLayout.LayoutParams(0, 0))
        }.also { emptyButton = it }
        button.text = label
        button.visibility = View.VISIBLE
    }

    protected override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        emptyRect.setEmpty()
        if (listBottom <= listTop) return
        val d = Ui.unit(act)
        val step = emptyStep(d)
        val buttonTop = listTop + 72 * step
        val halfWidth = minOf(56 * d, width / 2f)
        emptyRect.set(width / 2f - halfWidth, buttonTop, width / 2f + halfWidth, buttonTop + 34 * step)
        val button = emptyButton ?: return
        if (button.visibility != View.VISIBLE) return
        val x0 = emptyRect.left.roundToInt()
        val y0 = emptyRect.top.roundToInt()
        val x1 = emptyRect.right.roundToInt()
        val y1 = emptyRect.bottom.roundToInt()
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(Ui.sp(act, 12f), emptyRect.height() * .48f))
        button.measure(
            MeasureSpec.makeMeasureSpec(x1 - x0, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(y1 - y0, MeasureSpec.EXACTLY),
        )
        button.layout(x0, y0, x1, y1)
    }

    private fun emptyStep(d: Float): Float = minOf(d, (listBottom - listTop) / 116f)

    private fun emptyActionLabel(): String = if (searchQuery.isEmpty()) "导入书籍" else "清除搜索"

    private fun activateEmptyAction() {
        if (searchQuery.isNotEmpty()) applySearch("")
        else act.setScreen(TransferHubView(act))
    }

    protected override fun onDraw(c: Canvas) {
        val t = Ui.palette(act)
        c.drawColor(t[0])
        val d = Ui.unit(act)
        title.color = t[1]
        title.textSize = 19 * d
        small.textSize = 10.5f * d
        small.typeface = Ui.LABEL_FACE
        small.color = t[Ui.C_ON_SURFACE_VARIANT]
        val headingY = baseline(title, 19 * d)
        val summaryY = baseline(small, 38 * d)
        val left = maxOf(contentInset(d), roundInset(headingY + title.fontMetrics.top, d))
        val summary = if (searchQuery.isEmpty()) {
            "${books.size} 本 · 累计 ${Prefs.durationShort(model.state.value.totalSeconds)}"
        } else {
            "${books.size}/${all.size} 本 · 搜索：$searchQuery"
        }
        val summaryInset = maxOf(contentInset(d), roundInset(summaryY + small.fontMetrics.top, d))
        val heading = Ui.ellipsis(title, act.getString(R.string.library), width - 2 * left)
        val shown = Ui.ellipsis(small, summary, width - 2 * summaryInset)
        c.drawText(heading, (width - title.measureText(heading)) / 2f, headingY, title)
        c.drawText(shown, (width - small.measureText(shown)) / 2f, summaryY, small)

        c.save()
        c.clipRect(0f, listTop, width.toFloat(), listBottom)
        if (books.isEmpty()) {
            drawEmpty(c, t, d)
        } else {
            val first = maxOf(0, floor(scroll / rowH).toInt() - 1)
            val last = minOf(books.lastIndex, ceil((scroll + listBottom - listTop) / rowH).toInt() + 1)
            var y = listTop - scroll + first * rowH
            for (i in first..last) {
                drawM3Book(c, t, d, books[i], i, y)
                y += rowH
            }
        }
        c.restore()

        drawTabs(c, t, d)
        Ui.drawScrollBlur(c, 0f, listTop, width.toFloat(), listBottom, t[0],
            scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(act))
    }

    private fun baseline(p: Paint, centerY: Float): Float = centerY - (p.ascent() + p.descent()) / 2f

    private fun roundInset(y: Float, d: Float): Float {
        if (width <= 0 || height <= 0) return 0f
        return Ui.roundScreenInset(width.toFloat(), height.toFloat(), y, 2 * d).coerceIn(0f, width / 2f)
    }

    private fun contentInset(d: Float): Float = maxOf(24 * d, roundInset(49 * d, d))

    private fun bandInset(top: Float, bottom: Float, d: Float): Float {
        val clippedTop = maxOf(top, listTop)
        val clippedBottom = minOf(bottom, listBottom)
        if (clippedTop >= clippedBottom) return width / 2f
        return maxOf(contentInset(d), roundInset(clippedTop, d), roundInset(clippedBottom, d))
    }

    private fun drawM3Book(c: Canvas, t: IntArray, d: Float, book: ShelfBook, index: Int, top: Float) {
        val left = 8 * d
        val right = width - 8 * d
        val bottom = top + rowH
        card.color = t[Ui.C_SURFACE_LOW]
        cardRect.set(left, top, right, bottom)
        Ui.drawSurface(act, c, cardRect, card, index == 0, index == books.lastIndex)
        if (index < books.lastIndex) {
            accent.color = Ui.withAlpha(t[Ui.C_OUTLINE], 55)
            c.drawRect(left + 16 * d, bottom - maxOf(1f, d * .5f), right - 16 * d, bottom, accent)
        }
        c.save()
        c.clipRect(left, top, right, bottom)
        val name = book.name
        val percent = book.progress.percent.coerceIn(0, 100)
        drawBookHeading(c, t, d, top + 20 * d, book, percent)
        drawBookProgress(c, t, d, book, percent, top + 47 * d, top + 52 * d)
        actionRects(index, pinRect, deleteRect)
        drawM3Chip(c, t, pinRect, if (book.pinned) "取消置顶" else "置顶", danger = false)
        val armed = name == deleteArmed
        drawM3Chip(c, t, deleteRect, if (armed) "确认删除" else "删除", armed)
        c.restore()
    }

    private fun drawBookProgress(c: Canvas, t: IntArray, d: Float, book: ShelfBook, percent: Int, chapterY: Float, barTop: Float) {
        val chapter = book.progress.title.takeIf { it.trim { ch -> ch <= ' ' }.isNotEmpty() }
            ?: if (percent > 0) "第 ${book.progress.chapter + 1} 章" else "尚未开始阅读"
        small.textSize = Ui.sp(act, 10f)
        small.typeface = Ui.BODY_FACE
        small.color = t[Ui.C_ON_SURFACE_VARIANT]
        val chapterLeft = bandInset(chapterY + small.ascent(), chapterY + small.descent(), d)
        var chapterRight = width - chapterLeft
        wordCounts[book.name]?.let { count ->
            value.textSize = Ui.sp(act, 9.5f)
            value.color = t[Ui.C_ON_SURFACE_VARIANT]
            val label = Ui.wordCountLabel(count)
            val labelWidth = value.measureText(label)
            c.drawText(label, chapterRight - labelWidth, chapterY, value)
            chapterRight = chapterRight - labelWidth - 6 * d
        }
        c.drawText(Ui.ellipsis(small, chapter, chapterRight - chapterLeft), chapterLeft, chapterY, small)
        val barBottom = barTop + 4 * d
        val barLeft = bandInset(barTop, barBottom, d)
        Ui.drawProgressBar(act, c, barLeft, barTop, width - barLeft, barBottom, percent / 100f,
            Ui.withAlpha(t[Ui.C_OUTLINE], 70), t[Ui.C_PRIMARY])
    }

    private fun drawBookHeading(c: Canvas, t: IntArray, d: Float, cy: Float, book: ShelfBook, percent: Int) {
        val epub = book.name.endsWith(".epub", ignoreCase = true)
        val format = if (epub) "EPUB" else "TXT"
        item.textSize = 14.5f * d
        item.color = t[Ui.C_ON_SURFACE]
        small.textSize = 8.5f * d
        small.typeface = Ui.LABEL_FACE
        value.textSize = 11.5f * d
        value.color = t[Ui.C_PRIMARY]
        val half = maxOf(16 * d, (item.descent() - item.ascent()) / 2f)
        var left = bandInset(cy - half, cy + half, d)
        var right = width - left
        val titleText = book.title
        val titleSpace = minOf(item.measureText(titleText), 4 * item.textSize)
        val progress = if (percent == 0) "未读" else "$percent%"
        val progressWidth = value.measureText(progress)
        val gap = 5 * d
        val tagWidth = 32 * d
        if (right - left >= titleSpace + tagWidth + gap) {
            chip.color = t[if (epub) Ui.C_TERTIARY_CONTAINER else Ui.C_SECONDARY_CONTAINER]
            c.drawRoundRect(left, cy - half, left + tagWidth, cy + half, 10 * d, 10 * d, chip)
            small.color = t[if (epub) Ui.C_ON_TERTIARY_CONTAINER else Ui.C_ON_SECONDARY_CONTAINER]
            c.drawText(format, left + (tagWidth - small.measureText(format)) / 2f, baseline(small, cy), small)
            left += tagWidth + gap
        }
        if (right - left >= titleSpace + progressWidth + gap) {
            c.drawText(progress, right - progressWidth, baseline(value, cy), value)
            right -= progressWidth + gap
        }
        c.drawText(Ui.ellipsis(item, titleText, right - left), left, baseline(item, cy), item)
    }

    private fun drawM3Chip(c: Canvas, t: IntArray, rect: RectF, label: String, danger: Boolean) {
        if (rect.isEmpty) return
        chip.color = t[if (danger) Ui.C_ERROR else Ui.C_SECONDARY_CONTAINER]
        val radius = Ui.buttonRadius(act, rect.height())
        c.drawRoundRect(rect, radius, radius, chip)
        action.color = t[if (danger) Ui.C_ON_ERROR else Ui.C_ON_SECONDARY_CONTAINER]
        c.drawText(label, rect.centerX() - action.measureText(label) / 2f, baseline(action, rect.centerY()), action)
    }

    private fun actionRects(index: Int, pin: RectF, delete: RectF) {
        val d = Ui.unit(act)
        val rowTop = listTop - scroll + index * rowH
        val middle = width / 2f
        action.textSize = Ui.sp(act, 9.5f)
        action.typeface = Ui.LABEL_FACE
        val y1 = rowTop + rowH - 4 * d
        val y0 = maxOf(rowTop + 48 * d, y1 - 34 * d)
        val baseline = baseline(action, (y0 + y1) / 2f)
        val metrics = action.fontMetrics
        val left = bandInset(baseline + metrics.top, baseline + metrics.bottom, d)
        if (middle - 2 * d - left < action.measureText("确认删除")) {
            pin.setEmpty()
            delete.setEmpty()
            return
        }
        pin.set(left, y0, middle - 2 * d, y1)
        delete.set(middle + 2 * d, y0, width - left, y1)
    }

    private fun drawEmpty(c: Canvas, t: IntArray, d: Float) {
        val cx = width / 2f
        val step = emptyStep(d)
        val filtered = searchQuery.isNotEmpty()
        small.color = t[1]
        small.textSize = Ui.sp(act, 17f)
        val heading = if (filtered) "没有匹配的书籍" else "书架还是空的"
        c.drawText(heading, cx - small.measureText(heading) / 2f, listTop + 34 * step, small)
        small.textSize = Ui.sp(act, 10.5f)
        small.color = t[2]
        val description = if (filtered) "点下方清除搜索" else "扫码传书，或从文件夹导入 .txt / .epub"
        val shown = Ui.ellipsis(small, description, width - 32 * d)
        c.drawText(shown, cx - small.measureText(shown) / 2f, listTop + 54 * step, small)
    }

    private fun drawTabs(c: Canvas, t: IntArray, d: Float) {
        val y = 49 * d
        val h = 28 * d
        val gap = 4 * d
        tabLeft = contentInset(d)
        tabRight = width - tabLeft
        val available = tabRight - tabLeft
        small.textSize = Ui.sp(act, 10.5f)
        small.typeface = Ui.LABEL_FACE
        val minCell = TABS.indices.maxOf { small.measureText(tabLabel(it)) + 8 * d }
        val cell = maxOf(minCell, (available - TABS.lastIndex * gap) / TABS.size)
        tabMax = maxOf(0f, cell * TABS.size + gap * TABS.lastIndex - available)
        tabScroll = minOf(tabScroll, tabMax)
        var x = tabLeft - tabScroll
        c.save()
        c.clipRect(tabLeft, y, tabRight, y + h)
        for ((index, rect) in tabRects.withIndex()) {
            val label = tabLabel(index)
            rect.set(x, y, x + cell, y + h)
            val selected = index == 0
            chip.color = t[if (selected) Ui.C_PRIMARY_CONTAINER else Ui.C_SURFACE_HIGH]
            val radius = Ui.tabRadius(act, h)
            c.drawRoundRect(rect, radius, radius, chip)
            small.typeface = if (selected) Ui.LABEL_FACE else Ui.BODY_FACE
            small.color = t[if (selected) Ui.C_ON_PRIMARY_CONTAINER else Ui.C_ON_SURFACE]
            c.drawText(label, rect.centerX() - small.measureText(label) / 2f, baseline(small, rect.centerY()), small)
            x += cell + gap
        }
        c.restore()
    }

    private fun indexAt(y: Float): Int {
        if (y < listTop || y > listBottom) return -1
        val index = ((y - listTop + scroll) / rowH).toInt()
        return if (index in books.indices) index else -1
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                emptyButtonGesture = emptyButton?.visibility == View.VISIBLE && emptyRect.contains(e.x, e.y)
                if (emptyButtonGesture) beginTouch(e.x, e.y)
            }
            MotionEvent.ACTION_MOVE -> if (emptyButtonGesture) {
                val d = Ui.unit(act)
                if (abs(e.y - downY) > 8 * d || isHorizontalDrag(e.x - downX, e.y - downY, d)) {
                    emptyButtonGesture = false
                    dragged = true
                    return true
                }
            }
            MotionEvent.ACTION_UP -> if (emptyButtonGesture) {
                emptyButtonGesture = false
                if (!emptyRect.contains(e.x, e.y)) return true
            }
            MotionEvent.ACTION_CANCEL -> emptyButtonGesture = false
        }
        return super.onInterceptTouchEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginTouch(e.x, e.y)
            MotionEvent.ACTION_MOVE -> moveTouch(e.x, e.y)
            MotionEvent.ACTION_UP -> endTouch(e.x, e.y)
            MotionEvent.ACTION_CANCEL -> {
                cancelShelfPress()
                handler.removeCallbacks(clearDelete)
            }
        }
        return true
    }

    private fun beginTouch(x: Float, y: Float) {
        removeLongPress()
        downX = x
        downY = y
        dragged = false
        horizontal = false
        downInTabs = downY < listTop
        downIndex = if (downInTabs) -1 else indexAt(downY)
        if (downIndex >= 0) {
            val press = Runnable {
                dragged = true
                if (downIndex in books.indices) {
                    deleteArmed = null
                    handler.removeCallbacks(clearDelete)
                    val details = books[downIndex]
                    saveScrollAnchor()
                    Haptics.tick(act)
                    act.setScreen(BookMenuView(act, details.name))
                }
            }
            longPress = press
            handler.postDelayed(press, Ui.LIBRARY_LONG_PRESS_MS)
        }
    }

    private fun isHorizontalDrag(dx: Float, dy: Float, d: Float): Boolean =
        abs(dx) > 24 * d && abs(dx) > abs(dy) * 1.4f

    private fun moveTouch(x: Float, y: Float) {
        val d = Ui.unit(act)
        val dx = x - downX
        val dy = y - downY
        if (downInTabs) {
            if (abs(dx) > 6 * d) {
                removeLongPress()
                dragged = true
                tabScroll = (tabScroll - dx).coerceIn(0f, tabMax)
                downX = x
                invalidate()
            }
            return
        }
        if (!horizontal && isHorizontalDrag(dx, dy, d)) {
            horizontal = true
            removeLongPress()
        }
        if (horizontal) return
        if (abs(dy) > 8 * d) {
            dragged = true
            removeLongPress()
        }
        if (dragged) {
            scroll = (scroll - dy * act.settings.current.touchGain).coerceIn(0f, maxScroll().toFloat()).toInt()
            saveScrollAnchor()
            downY = y
            invalidate()
        }
    }

    private fun endTouch(x: Float, y: Float) {
        removeLongPress()
        if (downInTabs) {
            if (dragged || x < tabLeft || x > tabRight) return
            val tab = tabRects.indexOfFirst { it.contains(x, y) }
            if (tab >= 0) handleTab(tab)
            return
        }
        if (horizontal || dragged) return
        val index = indexAt(y)
        if (index < 0) return
        actionRects(index, pinRect, deleteRect)
        val book = books[index]
        when {
            pinRect.contains(x, y) -> {
                deleteArmed = null
                model.togglePin(book)
                invalidate()
            }
            deleteRect.contains(x, y) -> askDelete(book.name)
            else -> act.openBook(book.name)
        }
    }

    private fun tabLabel(index: Int): String = if (index == 1) "搜索" else act.getString(TABS[index])

    private fun handleTab(index: Int) {
        when (index) {
            1 -> showSearchDialog()
            2 -> act.setScreen(AllBookmarksView(act))
            3 -> act.setScreen(ReadingStatsView(act))
            4 -> act.setScreen(SettingsView(act, Runnable { act.showLibrary() }))
            5 -> act.setScreen(TransferHubView(act))
            else -> applySearch("")
        }
    }

    private fun applySearch(query: String) {
        cancelShelfPress()
        handler.removeCallbacks(clearDelete)
        scroll = 0
        saveScrollAnchor()
        model.applyQuery(query)
        renderShelf(model.state.value)
    }

    private fun showSearchDialog() {
        cancelShelfPress()
        shelfDialog = LibrarySearchDialog.show(act, all, searchQuery, object : LibrarySearchDialog.Callback {
            override fun onApply(query: String) = applySearch(query)

            override fun onOpenBook(name: String) = act.openBook(name)
        })
    }

    private fun dismissShelfDialog() {
        shelfDialog?.dismiss()
        shelfDialog = null
    }

    private fun askDelete(name: String) {
        if (name == deleteArmed) {
            deleteArmed = null
            handler.removeCallbacks(clearDelete)
            if (model.delete(name)) Haptics.success(act)
        } else {
            deleteArmed = name
            Haptics.warning(act)
            handler.removeCallbacks(clearDelete)
            handler.postDelayed(clearDelete, Ui.CONFIRM_TIMEOUT_MS)
        }
        invalidate()
    }

    private fun maxScroll(): Int {
        if (books.isEmpty()) return 0
        val end = listTop + books.size * rowH
        val centerLast = end - rowH / 2f - height / 2f
        return maxOf(0, maxOf(centerLast, end - listBottom).roundToInt())
    }

    private fun clampScroll() {
        if (height <= 0 || listBottom <= listTop) return
        scroll = scroll.coerceIn(0, maxScroll())
        saveScrollAnchor()
    }

    private fun saveScrollAnchor() {
        act.libraryScroll = scroll
        if (scroll == 0 || books.isEmpty()) {
            act.libraryAnchor = null
            act.libraryAnchorFraction = 0f
            return
        }
        val position = scroll / rowH
        val index = position.toInt().coerceIn(0, books.lastIndex)
        act.libraryAnchor = books[index].name
        act.libraryAnchorFraction = position - index
    }

    private fun removeLongPress() {
        longPress?.let(handler::removeCallbacks)
        longPress = null
    }

    private fun cancelShelfPress() {
        removeLongPress()
        downIndex = -1
        downInTabs = false
        dragged = true
        emptyButtonGesture = false
        deleteArmed = null
        invalidate()
    }

    override fun onPause() {
        dismissShelfDialog()
        cancelShelfPress()
        handler.removeCallbacks(clearDelete)
        super.onPause()
    }

    protected override fun onDetachedFromWindow() {
        dismissShelfDialog()
        cancelShelfPress()
        handler.removeCallbacks(clearDelete)
        super.onDetachedFromWindow()
    }

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        val step = Ui.dp(act, act.settings.current.crownScrollDp(delta))
        scroll = (scroll - step).coerceIn(0f, maxScroll().toFloat()).toInt()
        saveScrollAnchor()
        invalidate()
        return true
    }

    override fun handleKey(code: Int): Boolean {
        scroll = when (code) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT, KeyEvent.KEYCODE_DPAD_DOWN -> minOf(maxScroll(), scroll + rowH.toInt())
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS, KeyEvent.KEYCODE_DPAD_UP -> maxOf(0, scroll - rowH.toInt())
            else -> return false
        }
        saveScrollAnchor()
        invalidate()
        return true
    }

    private companion object {
        val TABS = intArrayOf(R.string.all_books, 0, R.string.bookmarks, R.string.statistics, R.string.settings, R.string.import_books)
    }
}
