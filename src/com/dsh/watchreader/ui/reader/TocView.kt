package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.Book
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.ui.library.LibraryGeometry
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** One TOC row; EPUB anchor rows carry a fragment but never a new progress coordinate. */
internal data class TocDisplayItem(
    val title: String,
    val chapter: Int,
    val offset: Int,
    val fragment: String?,
)

/** Convert Book coordinates into display-only TOC rows, independently testable. */
internal object TocItems {
    fun from(book: Book?): List<TocDisplayItem> {
        if (book == null) return emptyList()
        val anchors = (book as? EpubBook)?.tocItems().orEmpty()
        if (anchors.isNotEmpty()) {
            return anchors.map { TocDisplayItem(it.title, it.chapter, 0, it.fragment) }
        }
        return (0 until book.chapterCount()).map { index ->
            TocDisplayItem(book.chapterTitle(index), index, 0, null)
        }
    }
}

/** 目录：滚动列表，点章节或 EPUB 锚点跳转。 */
internal open class TocView(
    host: ScreenHost,
    private val book: Book?,
    private val current: Int,
    private val cb: Callback?,
    private val back: Screen
) : Screen(host) {
    fun interface Callback {
        fun onPick(chapter: Int, offset: Int)
    }

    private val entries = TocItems.from(book)
    private val anchored = (book as? EpubBook)?.tocItems()?.isNotEmpty() == true
    private val highlight = entries.indexOfFirst { it.chapter == current }.coerceAtLeast(0)
    private var pickToken = 0

    private val item = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val head = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = android.graphics.RectF()

    private val rowH: Float
    private val listTop: Float
    private var listBottom = 0f
    private var scroll: Int
    private var downY = 0f
    private var dragged = false
    private var pressedRow = -1

    init {
        val d = Ui.unit(context)
        rowH = 48 * d
        listTop = 58 * d
        head.textSize = Ui.sp(context, Ui.T_TITLE)
        head.typeface = Ui.TITLE_FACE
        item.textSize = Ui.sp(context, Ui.T_BODY)
        item.typeface = Ui.LABEL_FACE
        small.textSize = Ui.sp(context, 10.5f)
        small.typeface = Ui.BODY_FACE
        scroll = Math.max(0f, (highlight - 2) * rowH).toInt()
    }

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        listBottom = h - Ui.dp(context, 30f)
    }

    protected override fun onDraw(c: Canvas) {
        val t = Ui.palette(context)
        c.drawColor(t[Ui.C_BG])
        head.color = t[Ui.C_ON_SURFACE]
        val d = Ui.unit(context)
        val w = width.toFloat()
        val heading = "目录"
        val titleX = (w - head.measureText(heading)) / 2f
        c.drawText(
            heading, titleX,
            Ui.baseline(head.ascent(), head.descent(), 25 * d), head,
        )

        val count = "${entries.size} ${if (anchored) "项" else "章"}"
        small.textSize = Ui.sp(context, 10f)
        val cw = small.measureText(count) + 16 * d
        val ch = 17 * d
        val cx = (w - cw) / 2f
        val cy = 44 * d
        chip.color = t[Ui.C_PRIMARY_CONTAINER]
        c.drawRoundRect(
            cx, cy - ch / 2, cx + cw, cy + ch / 2,
            Ui.buttonRadius(context, ch), Ui.buttonRadius(context, ch), chip,
        )
        small.color = t[Ui.C_ON_PRIMARY_CONTAINER]
        c.drawText(
            count, cx + 8 * d,
            Ui.baseline(small.ascent(), small.descent(), cy), small,
        )

        c.save()
        c.clipRect(0f, listTop, w, listBottom)
        var y = listTop - scroll
        var row = 0
        while (row < entries.size) {
            if (y + rowH >= listTop - rowH && y <= listBottom + rowH) {
                val selected = row == highlight
                val cardBottom = y + rowH - 6 * d
                val band = LibraryGeometry.bandInset(
                    width, height, listTop, listBottom, y + 2 * d, cardBottom, d,
                )
                val left = maxOf(13 * d, band - 8 * d)
                val right = width - left
                card.color = if (selected) t[Ui.C_PRIMARY_CONTAINER] else Ui.cardHighColor(context, t)
                cardRect.set(left, y + 2 * d, right, cardBottom)
                Ui.drawSurface(context, c, cardRect, card, true, true)
                if (row == pressedRow) {
                    pressPaint.color = Ui.withAlpha(t[Ui.C_PRIMARY], 28)
                    Ui.drawSurface(context, c, cardRect, pressPaint, true, true)
                }
                Ui.drawSurfaceStroke(
                    context, c, cardRect, t[Ui.C_OUTLINE], first = true, last = true,
                )
                c.save()
                Ui.clipSurface(context, c, cardRect, first = true, last = true)
                item.color = if (selected) t[Ui.C_ON_PRIMARY_CONTAINER] else t[Ui.C_ON_SURFACE]
                val textLeft = maxOf(band, 13 * d) + 12 * d
                val textRight = width - maxOf(band, 13 * d) - 12 * d
                val label = Ui.ellipsis(item, entries[row].title, (textRight - textLeft).coerceAtLeast(1f))
                c.drawText(
                    label, textLeft,
                    Ui.baseline(item.ascent(), item.descent(), (y + 2 * d + cardBottom) / 2f), item,
                )
                c.restore()
            }
            y += rowH
            row++
        }
        c.restore()
        Ui.drawScrollBlur(
            c, 0f, listTop, w, listBottom, t[Ui.C_BG],
            scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(context)
        )
    }

    private fun maxScroll(): Int =
        Math.max(0, (entries.size * rowH - (listBottom - listTop)).toInt())

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                downY = e.y
                dragged = false
                pressedRow = if (e.y >= listTop && e.y <= listBottom) {
                    ((e.y - listTop + scroll) / rowH).toInt().takeIf { it in entries.indices } ?: -1
                } else {
                    -1
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - downY
                if (abs(dy) > Ui.dp(context, 8f)) {
                    dragged = true
                    pressedRow = -1
                }
                if (dragged) {
                    scroll = Math.max(0f, Math.min(maxScroll().toFloat(), scroll - dy * host.settings.current.touchGain)).toInt()
                    downY = e.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged && e.y > listTop && e.y < listBottom) {
                    val row = ((e.y - listTop + scroll) / rowH).toInt()
                    if (row in entries.indices) pick(row)
                }
                pressedRow = -1
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragged = false
                pressedRow = -1
                invalidate()
            }
        }
        return true
    }

    private fun pick(row: Int) {
        val entry = entries[row]
        if (entry.fragment.isNullOrEmpty()) {
            cb?.onPick(entry.chapter, entry.offset)
            return
        }
        val epub = book as? EpubBook ?: run {
            cb?.onPick(entry.chapter, 0)
            return
        }
        val token = ++pickToken
        launchWhileAttached {
            val offset = withContext(Dispatchers.IO) {
                try {
                    epub.anchorOffset(entry.chapter, entry.fragment)
                } catch (_: Exception) {
                    0
                } catch (_: OutOfMemoryError) {
                    0
                }
            }
            post {
                if (token == pickToken && host.isCurrent(this@TocView)) cb?.onPick(entry.chapter, offset)
            }
        }
    }

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        val step = Ui.dp(context, host.settings.current.crownScrollDp(delta))
        scroll = Math.max(0f, Math.min(maxScroll().toFloat(), scroll - step)).toInt()
        invalidate()
        return true
    }

    override fun handleKey(code: Int): Boolean {
        scroll = when (code) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT, KeyEvent.KEYCODE_DPAD_DOWN -> Math.min(maxScroll(), scroll + rowH.toInt())
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS, KeyEvent.KEYCODE_DPAD_UP -> Math.max(0, scroll - rowH.toInt())
            else -> return false
        }
        invalidate()
        return true
    }

    override fun onBack(): Boolean {
        host.setScreen(back)
        return true
    }
}
