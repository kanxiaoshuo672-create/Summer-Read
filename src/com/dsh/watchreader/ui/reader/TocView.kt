package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.Book
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.epub.EpubBook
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

    private val rowH: Float
    private val listTop: Float
    private var listBottom = 0f
    private var scroll: Int
    private var downY = 0f
    private var dragged = false

    init {
        val d = Ui.unit(context)
        rowH = 48 * d
        listTop = 74 * d
        head.textSize = Ui.headlineSize(context)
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
        c.drawColor(t[0])
        head.color = t[1]
        val d = Ui.unit(context)
        val pad = 26 * d
        val heading = "目录"
        val titleX = (width - head.measureText(heading)) / 2f
        c.drawText(heading, titleX, 38 * d, head)

        val count = "${entries.size} ${if (anchored) "项" else "章"}"
        small.textSize = Ui.sp(context, 10f)
        val cw = small.measureText(count) + 16 * d
        val ch = 16 * d
        val cx = (width - cw) / 2f
        chip.color = t[Ui.C_PRIMARY_CONTAINER]
        c.drawRoundRect(cx, 50 * d, cx + cw, 50 * d + ch, Ui.buttonRadius(context, ch), Ui.buttonRadius(context, ch), chip)
        small.color = t[Ui.C_ON_PRIMARY_CONTAINER]
        c.drawText(count, cx + 8 * d, 50 * d + ch * 0.7f, small)

        c.save()
        c.clipRect(0f, listTop, width.toFloat(), listBottom)
        var y = listTop - scroll
        var row = 0
        while (row < entries.size) {
            if (y + rowH >= listTop - rowH && y <= listBottom + rowH) {
                val selected = row == highlight
                card.color = if (selected) t[Ui.C_PRIMARY_CONTAINER] else Ui.cardHighColor(context, t)
                c.drawRoundRect(
                    pad - 8 * d, y + 2 * d, width - pad + 8 * d,
                    y + rowH - 6 * d, Ui.cardRadius(context), Ui.cardRadius(context), card
                )
                c.save()
                c.clipRect(pad - 8 * d, y + 2 * d, width - pad + 8 * d, y + rowH - 6 * d)
                item.color = if (selected) t[Ui.C_ON_PRIMARY_CONTAINER] else t[1]
                val label = Ui.ellipsis(item, entries[row].title, width - 2 * pad - 16 * d)
                c.drawText(label, pad + 4 * d, y + 27 * d, item)
                c.restore()
            }
            y += rowH
            row++
        }
        c.restore()
        Ui.drawScrollBlur(
            c, 0f, listTop, width.toFloat(), listBottom, t[0],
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
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - downY
                if (abs(dy) > Ui.dp(context, 8f)) dragged = true
                if (dragged) {
                    scroll = Math.max(0f, Math.min(maxScroll().toFloat(), scroll - dy * host.settings.current.touchGain)).toInt()
                    downY = e.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> if (!dragged && e.y > listTop && e.y < listBottom) {
                val row = ((e.y - listTop + scroll) / rowH).toInt()
                if (row in entries.indices) pick(row)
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
