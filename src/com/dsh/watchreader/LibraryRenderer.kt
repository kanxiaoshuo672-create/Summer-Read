package com.dsh.watchreader

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.ui.library.LibraryLayout
import com.dsh.watchreader.ui.library.ShelfMetrics
import com.dsh.watchreader.viewmodel.title
import github.summer_moon.dsh.R
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 书架绘制：只读 RenderState 并画 Canvas，不修改 ViewModel、不做触摸判定。
 */
internal class LibraryRenderer(private val act: MainActivity) {
    val rowHeight: Float = 98 * Ui.unit(act)
    val listTop: Float = 83 * Ui.unit(act)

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
    private val tabRects = Array(TABS.size) { RectF() }

    var tabScroll: Float = 0f
        private set
    var tabMax: Float = 0f
        private set
    var tabLeft: Float = 0f
        private set
    var tabRight: Float = 0f
        private set

    data class RenderState(
        val books: List<ShelfBook>,
        val allCount: Int,
        val query: String,
        val totalSeconds: Int,
        val wordCounts: Map<String, Long>,
        val scroll: Int,
        val deleteArmed: String?,
        val listBottom: Float,
        val width: Int,
        val height: Int,
    )

    fun setTabScroll(value: Float) {
        tabScroll = value.coerceIn(0f, tabMax)
    }

    fun tabIndexAt(x: Float, y: Float): Int = tabRects.indexOfFirst { it.contains(x, y) }

    fun actionBounds(index: Int, scroll: Int, listBottom: Float, width: Int, height: Int): LibraryLayout.ActionBounds? {
        val d = Ui.unit(act)
        action.textSize = Ui.sp(act, 9.5f)
        action.typeface = Ui.LABEL_FACE
        return LibraryLayout.actionBounds(
            width = width,
            d = d,
            rowTop = listTop - scroll + index * rowHeight,
            rowHeight = rowHeight,
            textAscent = action.fontMetrics.top,
            textDescent = action.fontMetrics.bottom,
            deleteLabelWidth = action.measureText("确认删除"),
            insetAt = { top, bottom ->
                LibraryGeometry.bandInset(width, height, listTop, listBottom, top, bottom, d)
            },
        )
    }

    fun draw(canvas: Canvas, state: RenderState) {
        val colors = Ui.palette(act)
        val d = Ui.unit(act)
        canvas.drawColor(colors[0])
        drawHeader(canvas, state, colors, d)
        canvas.save()
        canvas.clipRect(0f, listTop, state.width.toFloat(), state.listBottom)
        if (state.books.isEmpty()) {
            drawEmpty(canvas, state, colors, d)
        } else {
            val first = maxOf(0, floor(state.scroll / rowHeight).toInt() - 1)
            val last = minOf(
                state.books.lastIndex,
                ceil((state.scroll + state.listBottom - listTop) / rowHeight).toInt() + 1,
            )
            var y = listTop - state.scroll + first * rowHeight
            for (index in first..last) {
                drawBook(canvas, state, colors, d, state.books[index], index, y)
                y += rowHeight
            }
        }
        canvas.restore()
        drawTabs(canvas, colors, d, state)
        Ui.drawScrollBlur(
            canvas, 0f, listTop, state.width.toFloat(), state.listBottom, colors[0],
            state.scroll.toFloat(), maxScroll(state).toFloat(), Ui.scrollBlurEdge(act),
        )
    }

    private fun drawHeader(canvas: Canvas, state: RenderState, colors: IntArray, d: Float) {
        title.color = colors[1]
        title.textSize = 19 * d
        small.textSize = 10.5f * d
        small.typeface = Ui.LABEL_FACE
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val headingY = LibraryGeometry.baseline(title.ascent(), title.descent(), 19 * d)
        val summaryY = LibraryGeometry.baseline(small.ascent(), small.descent(), 38 * d)
        val left = maxOf(
            LibraryGeometry.contentInset(state.width, state.height, d),
            LibraryGeometry.roundInset(state.width, state.height, headingY + title.fontMetrics.top, 2 * d),
        )
        val summary = if (state.query.isEmpty()) {
            "${state.books.size} 本 · 累计 ${ReadingDuration.short(state.totalSeconds)}"
        } else {
            "${state.books.size}/${state.allCount} 本 · 搜索：${state.query}"
        }
        val summaryInset = maxOf(
            LibraryGeometry.contentInset(state.width, state.height, d),
            LibraryGeometry.roundInset(state.width, state.height, summaryY + small.fontMetrics.top, 2 * d),
        )
        val heading = Ui.ellipsis(title, act.getString(R.string.library), state.width - 2 * left)
        val shown = Ui.ellipsis(small, summary, state.width - 2 * summaryInset)
        canvas.drawText(heading, (state.width - title.measureText(heading)) / 2f, headingY, title)
        canvas.drawText(shown, (state.width - small.measureText(shown)) / 2f, summaryY, small)
    }

    private fun drawBook(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        book: ShelfBook,
        index: Int,
        top: Float,
    ) {
        val left = 8 * d
        val right = state.width - 8 * d
        val bottom = top + rowHeight
        card.color = colors[Ui.C_SURFACE_LOW]
        cardRect.set(left, top, right, bottom)
        Ui.drawSurface(act, canvas, cardRect, card, index == 0, index == state.books.lastIndex)
        if (index < state.books.lastIndex) {
            accent.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 55)
            canvas.drawRect(left + 16 * d, bottom - maxOf(1f, d * .5f), right - 16 * d, bottom, accent)
        }
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        val percent = book.progress.percent.coerceIn(0, 100)
        drawBookHeading(canvas, state, colors, d, top + 20 * d, book, percent)
        drawBookProgress(canvas, state, colors, d, book, percent, top + 47 * d, top + 52 * d)
        val bounds = actionBounds(index, state.scroll, state.listBottom, state.width, state.height)
        if (bounds != null) {
            pinRect.set(bounds.pinLeft, bounds.pinTop, bounds.pinRight, bounds.pinBottom)
            deleteRect.set(bounds.deleteLeft, bounds.deleteTop, bounds.deleteRight, bounds.deleteBottom)
            drawChip(canvas, colors, pinRect, if (book.pinned) "取消置顶" else "置顶", danger = false)
            val armed = book.name == state.deleteArmed
            drawChip(canvas, colors, deleteRect, if (armed) "确认删除" else "删除", armed)
        }
        canvas.restore()
    }

    private fun drawBookProgress(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        book: ShelfBook,
        percent: Int,
        chapterY: Float,
        barTop: Float,
    ) {
        val chapter = book.progress.title.takeIf { it.trim { ch -> ch <= ' ' }.isNotEmpty() }
            ?: if (percent > 0) "第 ${book.progress.chapter + 1} 章" else "尚未开始阅读"
        small.textSize = Ui.sp(act, 10f)
        small.typeface = Ui.BODY_FACE
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val chapterLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom,
            chapterY + small.ascent(), chapterY + small.descent(), d,
        )
        var chapterRight = state.width - chapterLeft
        state.wordCounts[book.name]?.let { count ->
            value.textSize = Ui.sp(act, 9.5f)
            value.color = colors[Ui.C_ON_SURFACE_VARIANT]
            val label = Ui.wordCountLabel(count)
            val labelWidth = value.measureText(label)
            canvas.drawText(label, chapterRight - labelWidth, chapterY, value)
            chapterRight -= labelWidth + 6 * d
        }
        canvas.drawText(Ui.ellipsis(small, chapter, chapterRight - chapterLeft), chapterLeft, chapterY, small)
        val barBottom = barTop + 4 * d
        val barLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom, barTop, barBottom, d,
        )
        Ui.drawProgressBar(
            act, canvas, barLeft, barTop, state.width - barLeft, barBottom, percent / 100f,
            Ui.withAlpha(colors[Ui.C_OUTLINE], 70), colors[Ui.C_PRIMARY],
        )
    }

    private fun drawBookHeading(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        centerY: Float,
        book: ShelfBook,
        percent: Int,
    ) {
        val epub = book.name.endsWith(".epub", ignoreCase = true)
        val format = if (epub) "EPUB" else "TXT"
        item.textSize = 14.5f * d
        item.color = colors[Ui.C_ON_SURFACE]
        small.textSize = 8.5f * d
        small.typeface = Ui.LABEL_FACE
        value.textSize = 11.5f * d
        value.color = colors[Ui.C_PRIMARY]
        val half = maxOf(16 * d, (item.descent() - item.ascent()) / 2f)
        var left = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom, centerY - half, centerY + half, d,
        )
        var right = state.width - left
        val titleText = book.title
        val titleSpace = minOf(item.measureText(titleText), 4 * item.textSize)
        val progress = if (percent == 0) "未读" else "$percent%"
        val progressWidth = value.measureText(progress)
        val gap = 5 * d
        val tagWidth = 32 * d
        if (right - left >= titleSpace + tagWidth + gap) {
            chip.color = colors[if (epub) Ui.C_TERTIARY_CONTAINER else Ui.C_SECONDARY_CONTAINER]
            canvas.drawRoundRect(left, centerY - half, left + tagWidth, centerY + half, 10 * d, 10 * d, chip)
            small.color = colors[if (epub) Ui.C_ON_TERTIARY_CONTAINER else Ui.C_ON_SECONDARY_CONTAINER]
            canvas.drawText(
                format, left + (tagWidth - small.measureText(format)) / 2f,
                LibraryGeometry.baseline(small.ascent(), small.descent(), centerY), small,
            )
            left += tagWidth + gap
        }
        if (right - left >= titleSpace + progressWidth + gap) {
            canvas.drawText(
                progress, right - progressWidth,
                LibraryGeometry.baseline(value.ascent(), value.descent(), centerY), value,
            )
            right -= progressWidth + gap
        }
        canvas.drawText(
            Ui.ellipsis(item, titleText, right - left), left,
            LibraryGeometry.baseline(item.ascent(), item.descent(), centerY), item,
        )
    }

    private fun drawChip(canvas: Canvas, colors: IntArray, rect: RectF, label: String, danger: Boolean) {
        if (rect.isEmpty) return
        chip.color = colors[if (danger) Ui.C_ERROR else Ui.C_SECONDARY_CONTAINER]
        val radius = Ui.buttonRadius(act, rect.height())
        canvas.drawRoundRect(rect, radius, radius, chip)
        action.color = colors[if (danger) Ui.C_ON_ERROR else Ui.C_ON_SECONDARY_CONTAINER]
        canvas.drawText(
            label, rect.centerX() - action.measureText(label) / 2f,
            LibraryGeometry.baseline(action.ascent(), action.descent(), rect.centerY()), action,
        )
    }

    private fun drawEmpty(canvas: Canvas, state: RenderState, colors: IntArray, d: Float) {
        val cx = state.width / 2f
        val step = LibraryGeometry.emptyStep(d, listTop, state.listBottom)
        val filtered = state.query.isNotEmpty()
        small.color = colors[1]
        small.textSize = Ui.sp(act, 17f)
        val heading = if (filtered) "没有匹配的书籍" else "书架还是空的"
        canvas.drawText(heading, cx - small.measureText(heading) / 2f, listTop + 34 * step, small)
        small.textSize = Ui.sp(act, 10.5f)
        small.color = colors[2]
        val description = if (filtered) "点下方清除搜索" else "扫码传书，或从文件夹导入 .txt / .epub"
        val shown = Ui.ellipsis(small, description, state.width - 32 * d)
        canvas.drawText(shown, cx - small.measureText(shown) / 2f, listTop + 54 * step, small)
    }

    private fun drawTabs(canvas: Canvas, colors: IntArray, d: Float, state: RenderState) {
        small.textSize = Ui.sp(act, 10.5f)
        small.typeface = Ui.LABEL_FACE
        val strip = LibraryLayout.tabStrip(
            width = state.width,
            d = d,
            leftInset = LibraryGeometry.contentInset(state.width, state.height, d),
            labelWidths = TABS.indices.map { small.measureText(tabLabel(it)) },
            scroll = tabScroll,
        )
        tabLeft = strip.left
        tabRight = strip.right
        tabMax = strip.maxScroll
        tabScroll = minOf(tabScroll, tabMax)
        canvas.save()
        canvas.clipRect(tabLeft, strip.top, tabRight, strip.top + strip.height)
        for ((index, rect) in tabRects.withIndex()) {
            val label = tabLabel(index)
            val x = strip.x(index, tabScroll)
            rect.set(x, strip.top, x + strip.cell, strip.top + strip.height)
            val selected = index == 0
            chip.color = colors[if (selected) Ui.C_PRIMARY_CONTAINER else Ui.C_SURFACE_HIGH]
            val radius = Ui.tabRadius(act, strip.height)
            canvas.drawRoundRect(rect, radius, radius, chip)
            small.typeface = if (selected) Ui.LABEL_FACE else Ui.BODY_FACE
            small.color = colors[if (selected) Ui.C_ON_PRIMARY_CONTAINER else Ui.C_ON_SURFACE]
            canvas.drawText(
                label, rect.centerX() - small.measureText(label) / 2f,
                LibraryGeometry.baseline(small.ascent(), small.descent(), rect.centerY()), small,
            )
        }
        canvas.restore()
    }

    fun tabLabel(index: Int): String = if (index == 1) "搜索" else act.getString(TABS[index])

    private fun maxScroll(state: RenderState): Int =
        ShelfMetrics.maxScroll(state.books.size, rowHeight, listTop, state.listBottom, state.height)

    private companion object {
        val TABS = intArrayOf(R.string.all_books, 0, R.string.bookmarks, R.string.statistics, R.string.settings, R.string.import_books)
    }
}
