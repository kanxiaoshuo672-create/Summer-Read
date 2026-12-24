package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.view.MotionEvent
import android.widget.Toast
import com.dsh.watchreader.viewmodel.BookmarksViewModel
import com.dsh.watchreader.viewmodel.BookmarksViewModel.BookGroup
import kotlin.math.abs

/** 全局书签按书籍分组；点击跳转，长按两次删除。 */
internal open class AllBookmarksView(
    host: ScreenHost,
    private val initialGroup: String? = null,
    private val initialScroll: Int = 0,
) : Screen(host) {
    private val model = screenModel { BookmarksViewModel(host.catalog, host.bookmarks) }

    private val title = textPaint(Ui.headlineSize(context), Ui.TITLE_FACE)
    private val small = textPaint(Ui.sp(context, 10.5f), Ui.BODY_FACE)
    private val bookLabel = textPaint(Ui.sp(context, 9.5f), Ui.LABEL_FACE)
    private val chapterTitle = textPaint(Ui.sp(context, 13f), Ui.LABEL_FACE)
    private val snippet = textPaint(Ui.sp(context, 10f), Ui.BODY_FACE)
    private val button = textPaint(Ui.sp(context, 10f), Ui.LABEL_FACE)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handler = Handler(Looper.getMainLooper())

    private val groups get() = model.state.value.groups
    private val selectedGroup get() = model.state.value.selectedGroup
    private val bookmarkCount get() = model.state.value.count
    private var groupScroll = 0
    private var backPressed = false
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
        val group = selectedGroup ?: return@Runnable
        val bookmark = group.bookmarks.getOrNull(downIndex) ?: return@Runnable
        longFired = true
        if (armedIndex == downIndex) {
            delete(group.name, bookmark)
        } else {
            armedIndex = downIndex
            Haptics.warning(context)
            handler.removeCallbacks(clearArmed)
            handler.postDelayed(clearArmed, Ui.CONFIRM_TIMEOUT_MS)
            invalidate()
        }
    }

    private fun textPaint(size: Float, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        typeface = face
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        model.refresh()
        // 从预览返回时恢复原来的书签分组与列表位置。
        if (initialGroup != null && model.state.value.groups.any { it.name == initialGroup }) {
            model.select(initialGroup)
            scroll = initialScroll
        }
        var previous = model.state.value.selectedName
        renderState(model.state) { state ->
            if (previous != null && state.selectedName == null) scroll = groupScroll
            previous = state.selectedName
            scroll = scroll.coerceIn(0, maxScroll())
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val d = Ui.unit(context)
        listTop = 56 * d
        listBottom = h - 10 * d
        rowHeight = 66 * d
        gap = 6 * d
        scroll = scroll.coerceIn(0, maxScroll())
    }

    private fun listSize() = selectedGroup?.bookmarks?.size ?: groups.size

    private fun maxScroll() = (listSize() * (rowHeight + gap) - (listBottom - listTop)).toInt().coerceAtLeast(0)

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        canvas.drawColor(colors[Ui.C_BG])
        val d = Ui.unit(context)
        val w = width.toFloat()
        val pad = 24 * d
        val group = selectedGroup
        title.color = colors[Ui.C_ON_SURFACE]
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val heading = if (group == null) "书签" else "本书书签"
        if (group != null) {
            button.color = colors[Ui.C_PRIMARY]
            canvas.drawText("‹ 返回", pad, 26 * d, button)
            title.textSize = Ui.sp(context, 12f)
        } else {
            title.textSize = Ui.headlineSize(context)
        }
        val titleWidth = title.measureText(heading)
        val titleX = if (group != null) w - pad - titleWidth else (w - titleWidth) / 2
        canvas.drawText(heading, titleX, 26 * d, title)
        val count = if (group == null) "$bookmarkCount 条 · ${groups.size} 本"
        else Ui.ellipsis(small, group.name, w - 2 * pad)
        val countX = (w - small.measureText(count)) / 2
        canvas.drawText(count, countX, 44 * d, small)

        canvas.save()
        canvas.clipRect(0f, listTop, w, listBottom)
        if (listSize() == 0) {
            val empty = "还没有书签"
            val tip = "阅读菜单 → 书签 → 添加当前位置"
            canvas.drawText(empty, (w - small.measureText(empty)) / 2, listTop + 44 * d, small)
            small.textSize = Ui.sp(context, 9.5f)
            canvas.drawText(tip, (w - small.measureText(tip)) / 2, listTop + 62 * d, small)
            small.textSize = Ui.sp(context, 10.5f)
        } else {
            for (index in 0 until listSize()) {
                val y = listTop - scroll + index * (rowHeight + gap)
                if (y + rowHeight < listTop || y > listBottom) continue
                if (group == null) drawGroup(canvas, colors, d, groups[index], y)
                else drawBookmark(canvas, colors, d, group.name, group.bookmarks[index], index, y)
            }
        }
        canvas.restore()
        Ui.drawScrollBlur(canvas, 0f, listTop, w, listBottom, colors[Ui.C_BG], scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(context))
    }

    private fun drawCard(canvas: Canvas, colors: IntArray, d: Float, y: Float) {
        card.color = Ui.cardColor(context, colors)
        val radius = Ui.cardRadius(context)
        canvas.drawRoundRect(24 * d, y, width - 24 * d, y + rowHeight, radius, radius, card)
    }

    private fun drawGroup(canvas: Canvas, colors: IntArray, d: Float, group: BookGroup, y: Float) {
        drawCard(canvas, colors, d, y)
        bookLabel.color = colors[Ui.C_ON_SURFACE]
        canvas.drawText(Ui.ellipsis(bookLabel, group.name, width - 80 * d), 38 * d, y + 28 * d, bookLabel)
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val count = "${group.bookmarks.size} 个书签  ›"
        canvas.drawText(count, width - 38 * d - small.measureText(count), y + 48 * d, small)
    }

    private fun drawBookmark(
        canvas: Canvas,
        colors: IntArray,
        d: Float,
        name: String,
        bookmark: Bookmark,
        index: Int,
        y: Float,
    ) {
        drawCard(canvas, colors, d, y)
        canvas.save()
        canvas.clipRect(24 * d, y, width - 24 * d, y + rowHeight)

        val armed = index == armedIndex
        small.textSize = Ui.sp(context, 10f)
        small.typeface = Ui.LABEL_FACE
        val right = if (armed) "再长按删除" else "${bookmark.percent}%"
        small.color = colors[if (armed) Ui.C_ERROR else Ui.C_PRIMARY]
        val rightX = width - 36 * d - small.measureText(right)
        canvas.drawText(right, rightX, y + 16 * d, small)

        val textLeft = 38 * d
        val textWidth = width - 2 * textLeft
        bookLabel.color = colors[Ui.C_PRIMARY]
        val bookWidth = rightX - textLeft - 8 * d
        canvas.drawText(Ui.ellipsis(bookLabel, name, bookWidth), textLeft, y + 16 * d, bookLabel)

        val chapter = bookmark.title.takeUnless { it.trim { char -> char <= ' ' }.isEmpty() }
            ?: "第 ${bookmark.chapter + 1} 章"
        chapterTitle.color = colors[Ui.C_ON_SURFACE]
        canvas.drawText(Ui.ellipsis(chapterTitle, chapter, textWidth), textLeft, y + 36 * d, chapterTitle)
        snippet.color = colors[Ui.C_ON_SURFACE_VARIANT]
        canvas.drawText(Ui.ellipsis(snippet, bookmark.snippet, textWidth), textLeft, y + 55 * d, snippet)
        small.typeface = Ui.BODY_FACE
        small.textSize = Ui.sp(context, 10.5f)
        canvas.restore()
    }

    private fun indexAt(y: Float): Int {
        if (y < listTop || y > listBottom || listSize() == 0) return -1
        val index = ((y - listTop + scroll) / (rowHeight + gap)).toInt()
        if (index !in 0 until listSize()) return -1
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
                backPressed = selectedGroup != null && event.y < listTop && event.x < 72 * d
                downIndex = if (backPressed) -1 else indexAt(event.y)
                if (selectedGroup != null && downIndex >= 0) handler.postDelayed(longPress, Ui.BOOKMARK_LONG_PRESS_MS)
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
                if (backPressed && event.y < listTop && event.x < 72 * d) {
                    onBack()
                    return true
                }
                val index = indexAt(event.y)
                if (index >= 0 && index == downIndex) {
                    val group = selectedGroup
                    if (group == null) openGroup(groups[index])
                    else open(group.name, group.bookmarks[index])
                }
            }
            MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
        }
        return true
    }

    private fun openGroup(group: BookGroup) {
        groupScroll = scroll
        model.select(group.name)
        scroll = 0
        armedIndex = -1
        handler.removeCallbacks(clearArmed)
        invalidate()
    }

    private fun open(name: String, bookmark: Bookmark) {
        if (!model.bookExists(name)) {
            Toast.makeText(context, "书籍已不在书架", Toast.LENGTH_SHORT).show()
            model.refresh()
            invalidate()
            return
        }
        val groupName = selectedGroup?.name
        val position = scroll
        host.openBookmarkPreview(name, bookmark.chapter, bookmark.offset) {
            host.setScreen(AllBookmarksView(host, groupName, position))
        }
    }

    private fun delete(name: String, bookmark: Bookmark) {
        model.remove(name, bookmark)
        Haptics.warning(context)
        armedIndex = -1
        handler.removeCallbacks(clearArmed)
        invalidate()
        Toast.makeText(context, "已删除书签", Toast.LENGTH_SHORT).show()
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
        handler.removeCallbacks(clearArmed)
        armedIndex = -1
        if (selectedGroup != null) {
            model.select(null)
            scroll = groupScroll.coerceIn(0, maxScroll())
            invalidate()
        } else {
            host.showLibrary()
        }
        return true
    }
}
