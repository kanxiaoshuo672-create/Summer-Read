package com.dsh.watchreader.ui

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.reader.ReaderView
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.view.MotionEvent
import android.widget.Toast
import com.dsh.watchreader.viewmodel.BookBookmarkViewModel
import kotlin.math.abs

/** 书签列表：添加当前位置、跳转、长按两次删除。 */
internal open class BookmarkView(
    host: ScreenHost,
    private val reader: ReaderView,
    private val book: Book,
    private val back: Runnable,
) : Screen(host) {
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.headlineSize(context)
        typeface = Ui.TITLE_FACE
    }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 10.5f)
        typeface = Ui.BODY_FACE
    }
    private val rowTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 13f)
        typeface = Ui.LABEL_FACE
    }
    private val rowSub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 10f)
        typeface = Ui.BODY_FACE
    }
    private val button = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 12f)
        typeface = Ui.LABEL_FACE
    }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handler = Handler(Looper.getMainLooper())
    private val addRect = RectF()
    private val model = screenModel { BookBookmarkViewModel(host.bookmarks, book.file().name) }
    private val items get() = model.state.value

    private var listTop = 0f
    private var listBottom = 0f
    private var rowHeight = 0f
    private var gap = 0f
    private var scroll = 0
    private var downY = 0f
    private var downIndex = -1
    private var dragged = false
    private var longFired = false
    private var armedIndex = -1
    private val clearArmed = Runnable {
        armedIndex = -1
        invalidate()
    }
    private val longPress = Runnable {
        if (downIndex !in items.indices) return@Runnable
        longFired = true
        if (armedIndex == downIndex) {
            delete(downIndex)
        } else {
            armedIndex = downIndex
            Haptics.warning(context)
            handler.removeCallbacks(clearArmed)
            handler.postDelayed(clearArmed, Ui.CONFIRM_TIMEOUT_MS)
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        model.refresh()
        renderState(model.state) {
            scroll = scroll.coerceIn(0, maxScroll())
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val d = Ui.unit(context)
        val pad = 24 * d
        addRect.set(pad, 54 * d, w - pad, 86 * d)
        listTop = 94 * d
        listBottom = h - 10 * d
        rowHeight = 62 * d
        gap = 6 * d
        scroll = scroll.coerceIn(0, maxScroll())
    }

    private fun maxScroll() = (items.size * (rowHeight + gap) - (listBottom - listTop)).toInt().coerceAtLeast(0)

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        canvas.drawColor(colors[Ui.C_BG])
        val d = Ui.unit(context)
        val w = width.toFloat()
        title.color = colors[Ui.C_ON_SURFACE]
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val heading = "书签"
        val count = "${items.size} 个书签"
        canvas.drawText(heading, (w - title.measureText(heading)) / 2, 26 * d, title)
        canvas.drawText(count, (w - small.measureText(count)) / 2, 44 * d, small)

        val exists = reader.bookmarkExists()
        chip.color = colors[if (exists) Ui.C_SURFACE_HIGH else Ui.C_PRIMARY]
        val radius = Ui.buttonRadius(context, addRect.height())
        canvas.drawRoundRect(addRect, radius, radius, chip)
        button.color = colors[if (exists) Ui.C_ON_SURFACE_VARIANT else Ui.C_ON_PRIMARY]
        val add = if (exists) "已在此处" else "＋ 添加当前位置"
        canvas.drawText(add, (w - button.measureText(add)) / 2, addRect.centerY() + button.textSize * 0.35f, button)

        canvas.save()
        canvas.clipRect(0f, listTop, w, listBottom)
        if (items.isEmpty()) {
            val empty = "还没有书签"
            val tip = "阅读菜单 → 书签 → 添加当前位置"
            canvas.drawText(empty, (w - small.measureText(empty)) / 2, listTop + 42 * d, small)
            small.textSize = Ui.sp(context, 9.5f)
            canvas.drawText(tip, (w - small.measureText(tip)) / 2, listTop + 60 * d, small)
            small.textSize = Ui.sp(context, 10.5f)
        } else {
            for ((index, bookmark) in items.withIndex()) {
                val y = listTop - scroll + index * (rowHeight + gap)
                if (y + rowHeight < listTop || y > listBottom) continue
                drawRow(canvas, colors, d, bookmark, index, y)
            }
        }
        canvas.restore()
        Ui.drawScrollBlur(canvas, 0f, listTop, w, listBottom, colors[Ui.C_BG], scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(context))
    }

    private fun drawRow(canvas: Canvas, colors: IntArray, d: Float, bookmark: Bookmark, index: Int, y: Float) {
        card.color = Ui.cardColor(context, colors)
        val inset = 24 * d
        val radius = Ui.cardRadius(context)
        canvas.drawRoundRect(inset, y, width - inset, y + rowHeight, radius, radius, card)
        canvas.save()
        canvas.clipRect(inset, y, width - inset, y + rowHeight)
        val chapter = bookmark.title.takeUnless { it.trim { char -> char <= ' ' }.isEmpty() }
            ?: book.chapterTitle(book.toDisplayPosition(bookmark.chapter, bookmark.offset).first)
                .takeUnless { it.trim { char -> char <= ' ' }.isEmpty() }
            ?: "第 ${bookmark.chapter + 1} 章"
        rowTitle.color = colors[Ui.C_ON_SURFACE]
        rowSub.color = colors[Ui.C_ON_SURFACE_VARIANT]

        val armed = index == armedIndex
        small.textSize = Ui.sp(context, 10f)
        small.typeface = Ui.LABEL_FACE
        val right = if (armed) "再长按删除" else "${bookmark.percent}%"
        small.color = colors[if (armed) Ui.C_ERROR else Ui.C_PRIMARY]
        val rightX = width - 36 * d - small.measureText(right)
        canvas.drawText(right, rightX, y + 23 * d, small)

        val textLeft = inset + 14 * d
        canvas.drawText(ellipsis(chapter, rightX - textLeft - 8 * d, rowTitle), textLeft, y + 23 * d, rowTitle)
        canvas.drawText(ellipsis(bookmark.snippet, width - 2 * textLeft, rowSub), textLeft, y + 43 * d, rowSub)
        small.typeface = Ui.BODY_FACE
        small.textSize = Ui.sp(context, 10.5f)
        canvas.restore()
    }

    private fun indexAt(y: Float): Int {
        if (y < listTop || y > listBottom || items.isEmpty()) return -1
        val index = ((y - listTop + scroll) / (rowHeight + gap)).toInt()
        if (index !in items.indices) return -1
        val top = listTop - scroll + index * (rowHeight + gap)
        return if (y >= top && y <= top + rowHeight) index else -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val d = Ui.unit(context)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(longPress)
                downY = event.y
                dragged = false
                longFired = false
                downIndex = indexAt(event.y)
                if (downIndex >= 0) handler.postDelayed(longPress, Ui.BOOKMARK_LONG_PRESS_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (abs(dy) > 8 * d) {
                    dragged = true
                    handler.removeCallbacks(longPress)
                }
                if (dragged) {
                    scrollByAmount(dy * host.settings.current.touchGain)
                    downY = event.y
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                if (dragged || longFired) return true
                if (addRect.contains(event.x, event.y)) {
                    add()
                } else {
                    val bookmark = items.getOrNull(indexAt(event.y))
                    if (bookmark != null) {
                        reader.openBookmark(bookmark.chapter, bookmark.offset)
                        back.run()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
        }
        return true
    }

    private fun add() {
        if (reader.bookmarkExists()) {
            Toast.makeText(context, "这里已经有书签了", Toast.LENGTH_SHORT).show()
            return
        }
        val added = reader.addBookmarkHere()
        if (added) Haptics.tick(context)
        model.refresh()
        invalidate()
        val message = if (added) "已添加书签" else "书签已满（最多 ${Limits.MAX_BOOKMARKS} 个）"
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    private fun delete(index: Int) {
        val bookmark = items.getOrNull(index) ?: return
        model.remove(bookmark)
        Haptics.warning(context)
        armedIndex = -1
        handler.removeCallbacks(clearArmed)
        invalidate()
        Toast.makeText(context, "已删除书签", Toast.LENGTH_SHORT).show()
    }

    private fun ellipsis(value: String?, width: Float, paint: TextPaint): String {
        if (value == null || paint.measureText(value) <= width) return value.orEmpty()
        var length = value.length
        while (length > 1 && paint.measureText(value.substring(0, length) + "…") > width) length--
        return value.substring(0, length) + "…"
    }

    private fun scrollByAmount(amount: Float) {
        scroll = (scroll - amount).toInt().coerceIn(0, maxScroll())
        invalidate()
    }

    override fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return false
        var value = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        scrollByAmount(Ui.dp(context, host.settings.current.crownScrollDp(value)))
        return true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        armedIndex = -1
        super.onDetachedFromWindow()
    }

    override fun onBack(): Boolean {
        handler.removeCallbacks(longPress)
        back.run()
        return true
    }
}
