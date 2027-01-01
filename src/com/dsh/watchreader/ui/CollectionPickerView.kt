package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.SeriesTitle
import com.dsh.watchreader.ui.library.LibraryGeometry
import android.graphics.RectF
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.view.MotionEvent
import android.widget.Toast
import com.dsh.watchreader.viewmodel.CollectionsViewModel
import kotlin.math.abs

/**
 * 书详情 →「归入合集」：选择已有合集、移出手动合集、新建合集，或让这本书
 * 退出按文件名自动合并。
 */
internal open class CollectionPickerView(host: ScreenHost, internal val name: String) : Screen(host) {
    private val model = screenModel {
        CollectionsViewModel(host.catalog, host.collections, name)
    }

    private val head = textPaint(Ui.T_TITLE, Ui.TITLE_FACE)
    private val subtitle = textPaint(10f, Ui.BODY_FACE)
    private val item = textPaint(12.5f, Ui.LABEL_FACE)
    private val value = textPaint(10f, Ui.BODY_FACE)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val cardRect = RectF()
    private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * Ui.unit(context)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val d get() = Ui.unit(context)
    private val rowPad get() = 30 * d
    private val pitch get() = 58 * d
    private var listTop = 0f
    private var listBottom = 0f
    private var scroll = 0
    private var downY = 0f
    private var downIndex = -1
    private var pressedIndex = -1
    private var dragged = false

    private sealed interface Item {
        data object Detach : Item
        data class Group(val name: String, val count: Int) : Item
        data object Create : Item
        data object Auto : Item
    }

    private fun items(): List<Item> {
        val state = model.state.value
        val list = ArrayList<Item>(state.groups.size + 3)
        list.add(Item.Detach)
        for (group in state.groups) list.add(Item.Group(group.name, group.books.size))
        list.add(Item.Create)
        // 已在手动合集里时自动合并不生效，不展示这个开关。
        if (state.current == null) list.add(Item.Auto)
        return list
    }

    private fun textPaint(size: Float, face: android.graphics.Typeface) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Ui.sp(context, size)
            typeface = face
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        model.refresh()
        renderState(model.state) { scroll = scroll.coerceIn(0, maxScroll()); invalidate() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        listTop = 58 * d
        listBottom = h - 28 * d
        scroll = scroll.coerceIn(0, maxScroll())
    }

    private fun maxScroll(): Int {
        val visible = listBottom - listTop
        if (visible <= 0) return 0
        return (items().size * pitch - visible).toInt().coerceAtLeast(0)
    }

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        canvas.drawColor(colors[Ui.C_BG])

        head.color = colors[Ui.C_ON_SURFACE]
        val title = "归入合集"
        canvas.drawText(
            title, (width - head.measureText(title)) / 2,
            Ui.baseline(head.ascent(), head.descent(), 25 * d), head,
        )

        subtitle.textSize = Ui.sp(context, 11f)
        subtitle.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val bookTitle = SeriesTitle.baseTitle(name)
        val shown = Ui.ellipsis(subtitle, bookTitle, width - 2 * rowPad)
        canvas.drawText(
            shown, (width - subtitle.measureText(shown)) / 2,
            Ui.baseline(subtitle.ascent(), subtitle.descent(), 44 * d), subtitle,
        )

        canvas.save()
        canvas.clipRect(0f, listTop, width.toFloat(), listBottom)
        val state = model.state.value
        for ((index, entry) in items().withIndex()) {
            val top = listTop + index * pitch - scroll
            if (top + pitch < listTop || top > listBottom) continue
            drawRow(
                canvas, colors, index, entry, top,
                state.current, state.autoIgnored, state.autoCount,
            )
        }
        canvas.restore()
    }

    private fun drawRow(
        canvas: Canvas,
        colors: IntArray,
        index: Int,
        entry: Item,
        top: Float,
        current: String?,
        autoIgnored: Boolean,
        autoCount: Int,
    ) {
        val margin = 13 * d
        val left = margin
        val right = width - margin
        val cardTop = top + d
        val cardBottom = top + 52 * d
        val selected = when (entry) {
            Item.Detach -> current == null
            is Item.Group -> current.equals(entry.name, ignoreCase = true)
            else -> false
        }
        card.color = when {
            entry is Item.Create -> colors[Ui.C_PRIMARY]
            selected -> colors[Ui.C_PRIMARY_CONTAINER]
            else -> colors[Ui.C_SURFACE_HIGH]
        }
        cardRect.set(left, cardTop, right, cardBottom)
        UiCard.draw(context, canvas, cardRect, card, colors[Ui.C_OUTLINE], d)
        if (index == pressedIndex) {
            pressPaint.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 28)
            UiCard.fill(canvas, cardRect, pressPaint, d)
        }
        canvas.save()
        Ui.clipSurface(context, canvas, cardRect, first = true, last = true)

        val band = LibraryGeometry.bandInset(width, height, listTop, listBottom, cardTop, cardBottom, d)
        val textLeft = maxOf(band, margin) + 16 * d
        var rightEdge = width - maxOf(band, margin) - 16 * d
        val centerY = (cardTop + cardBottom) / 2f
        val foreground = when {
            entry is Item.Create -> colors[Ui.C_ON_PRIMARY]
            selected -> colors[Ui.C_ON_PRIMARY_CONTAINER]
            else -> colors[Ui.C_ON_SURFACE]
        }
        if (selected) {
            drawCheck(canvas, rightEdge - 6 * d, centerY, foreground)
            rightEdge -= 18 * d
        }
        item.typeface = Ui.LABEL_FACE
        item.textSize = Ui.sp(context, 14f)
        value.textSize = Ui.sp(context, 10.5f)
        item.color = foreground
        if (entry is Item.Create) {
            icon.color = foreground
            icon.strokeWidth = 1.8f * d
            val cx = textLeft + 5 * d
            val arm = 4 * d
            canvas.drawLine(cx - arm, centerY, cx + arm, centerY, icon)
            canvas.drawLine(cx, centerY - arm, cx, centerY + arm, icon)
            canvas.drawText(
                "新建合集", textLeft + 16 * d,
                Ui.baseline(item.ascent(), item.descent(), centerY), item,
            )
        } else {
            val label = when (entry) {
                Item.Detach -> "不归入合集"
                is Item.Group -> entry.name
                Item.Auto -> "自动合并同类分卷"
                Item.Create -> ""
            }
            val detail = when (entry) {
                Item.Detach -> if (autoCount > 1) "按卷号合并" else "单独计时"
                is Item.Group -> "${entry.count} 本"
                Item.Auto -> if (autoIgnored) "关闭" else if (autoCount > 1) "开启 · $autoCount 卷" else "开启"
                Item.Create -> ""
            }
            value.color = Ui.withAlpha(foreground, 200)
            val detailWidth = if (detail.isEmpty()) 0f else value.measureText(detail) + 10 * d
            if (detail.isNotEmpty()) {
                canvas.drawText(
                    detail, rightEdge - value.measureText(detail),
                    Ui.baseline(value.ascent(), value.descent(), centerY), value,
                )
            }
            canvas.drawText(
                Ui.ellipsis(item, label, (rightEdge - detailWidth - textLeft - 6 * d).coerceAtLeast(1f)),
                textLeft, Ui.baseline(item.ascent(), item.descent(), centerY), item,
            )
        }
        canvas.restore()
    }

    private fun drawCheck(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        val s = 4.5f * d
        check.color = color
        canvas.drawLine(cx - s, cy, cx - s * 0.15f, cy + s * 0.85f, check)
        canvas.drawLine(cx - s * 0.15f, cy + s * 0.85f, cx + s, cy - s * 0.9f, check)
    }

    private fun itemAt(screenY: Float): Int {
        if (screenY < listTop || screenY > listBottom) return -1
        val contentY = screenY - listTop + scroll
        val index = (contentY / pitch).toInt()
        return index.takeIf { it in items().indices } ?: -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                dragged = false
                downIndex = itemAt(event.y)
                pressedIndex = downIndex
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (!dragged && abs(dy) > 6 * d) {
                    dragged = true
                    pressedIndex = -1
                    invalidate()
                }
                if (dragged) {
                    scroll = (scroll - (dy * host.settings.current.touchGain).toInt()).coerceIn(0, maxScroll())
                    downY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) handleTap(event.y)
                dragged = false
                downIndex = -1
                pressedIndex = -1
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragged = false
                downIndex = -1
                pressedIndex = -1
                invalidate()
            }
        }
        return true
    }

    private fun handleTap(screenY: Float) {
        val index = itemAt(screenY)
        if (index < 0) return
        when (val entry = items().getOrNull(index) ?: return) {
            Item.Detach -> apply(null)
            is Item.Group -> apply(entry.name)
            Item.Create -> {
                Haptics.tick(context)
                val initial = model.state.value.suggestion.ifBlank { SeriesTitle.baseTitle(name) }
                CollectionNameDialog(host, initial) { chosen ->
                    if (model.assign(chosen)) finishAssign() else Toast.makeText(context, "合集名无效", Toast.LENGTH_SHORT).show()
                }.show()
            }
            Item.Auto -> {
                Haptics.click(context)
                model.setAutoIgnored(!model.state.value.autoIgnored)
            }
        }
    }

    private fun apply(collection: String?) {
        Haptics.tick(context)
        if (model.assign(collection)) finishAssign()
        else Toast.makeText(context, "保存失败", Toast.LENGTH_SHORT).show()
    }

    private fun finishAssign() {
        Haptics.success(context)
        Toast.makeText(context, "已更新合集", Toast.LENGTH_SHORT).show()
        host.setScreen(BookMenuView(host, name))
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll.toFloat()
    override fun listFlingMaxScroll() = maxScroll()
    override fun setListFlingScroll(value: Int) {
        scroll = value.coerceIn(0, maxScroll())
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return false
        var delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        scroll = (scroll - Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(delta), event.eventTime)))
            .toInt().coerceIn(0, maxScroll())
        invalidate()
        return true
    }

    override fun onBack(): Boolean {
        host.setScreen(BookMenuView(host, name))
        return true
    }
}
