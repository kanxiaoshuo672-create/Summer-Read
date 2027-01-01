package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.library.LibraryGeometry
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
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
    private val initialGroupScroll: Int = 0,
) : Screen(host) {
    private val model = screenModel { BookmarksViewModel(host.catalog, host.bookmarks) }

    private val title = textPaint(Ui.sp(context, Ui.T_TITLE), Ui.TITLE_FACE)
    private val small = textPaint(Ui.sp(context, 10.5f), Ui.BODY_FACE)
    private val groupTitle = textPaint(Ui.sp(context, 14.5f), Ui.TITLE_FACE)
    private val chapterTitle = textPaint(Ui.sp(context, 13.5f), Ui.TITLE_FACE)
    private val snippet = textPaint(Ui.sp(context, 10.5f), Ui.BODY_FACE)
    private val button = textPaint(Ui.sp(context, 11f), Ui.LABEL_FACE)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val backRect = RectF()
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
    private var pressedIndex = -1
    private var dragged = false
    private var longFired = false
    private var armedIndex = -1
    private var armedFadeIndex = -1
    private var armedProgress = 0f
    private var armedAnimator: ValueAnimator? = null
    private val clearArmed = Runnable {
        disarm()
    }
    private val longPress = Runnable {
        val group = selectedGroup ?: return@Runnable
        val bookmark = group.bookmarks.getOrNull(downIndex) ?: return@Runnable
        longFired = true
        if (armedIndex == downIndex) {
            delete(group.name, bookmark)
        } else {
            arm(downIndex)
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
            groupScroll = initialGroupScroll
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
        // 子页返回胶囊：按顶部实际跨度做圆屏内缩，热区与视觉范围一致。
        val top = 12 * d
        val bottom = 38 * d
        val inset = maxOf(
            13 * d,
            LibraryGeometry.roundInset(w, h, top, 2 * d),
            LibraryGeometry.roundInset(w, h, bottom, 2 * d),
        )
        backRect.set(inset, top, inset + 34 * d, bottom)
        scroll = scroll.coerceIn(0, maxScroll())
    }

    private fun listSize() = selectedGroup?.bookmarks?.size ?: groups.size

    private fun maxScroll() = (listSize() * (rowHeight + gap) - (listBottom - listTop)).toInt().coerceAtLeast(0)

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        canvas.drawColor(colors[Ui.C_BG])
        val d = Ui.unit(context)
        val w = width.toFloat()
        val group = selectedGroup
        title.color = colors[Ui.C_ON_SURFACE]
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        title.textSize = Ui.sp(context, Ui.T_TITLE)
        // 子页保持与其他页一致的 20sp 居中标题；当前书籍写在副标题里。
        val heading = "书签"
        val titleWidth = title.measureText(heading)
        canvas.drawText(
            heading, (w - titleWidth) / 2,
            Ui.baseline(title.ascent(), title.descent(), 25 * d), title,
        )
        val count = if (group == null) "$bookmarkCount 条 · ${groups.size} 本"
        else Ui.ellipsis(small, group.name, w - 2 * 40 * d)
        canvas.drawText(
            count, (w - small.measureText(count)) / 2,
            Ui.baseline(small.ascent(), small.descent(), 44 * d), small,
        )
        if (group != null) drawBackCapsule(canvas, colors, d)

        canvas.save()
        canvas.clipRect(0f, listTop, w, listBottom)
        if (listSize() == 0) {
            small.textSize = Ui.sp(context, 10.5f)
            val empty = "还没有书签"
            val tip = "阅读菜单 → 书签 → 添加当前位置"
            canvas.drawText(
                empty, (w - small.measureText(empty)) / 2,
                Ui.baseline(small.ascent(), small.descent(), listTop + 44 * d), small,
            )
            small.textSize = Ui.sp(context, 10f)
            canvas.drawText(
                tip, (w - small.measureText(tip)) / 2,
                Ui.baseline(small.ascent(), small.descent(), listTop + 62 * d), small,
            )
            small.textSize = Ui.sp(context, 10.5f)
        } else {
            for (index in 0 until listSize()) {
                val y = listTop - scroll + index * (rowHeight + gap)
                if (y + rowHeight < listTop || y > listBottom) continue
                if (group == null) drawGroup(canvas, colors, d, groups[index], index, y)
                else drawBookmark(canvas, colors, d, group.bookmarks[index], index, y)
            }
        }
        canvas.restore()
        Ui.drawScrollBlur(
            canvas, 0f, listTop, w, listBottom, colors[Ui.C_BG], scroll.toFloat(),
            maxScroll().toFloat(), Ui.scrollBlurEdge(context),
        )
    }

    private fun drawBackCapsule(canvas: Canvas, colors: IntArray, d: Float) {
        val radius = Ui.buttonRadius(context, backRect.height())
        chip.color = colors[Ui.C_SURFACE_LOW]
        canvas.drawRoundRect(backRect, radius, radius, chip)
        button.color = colors[Ui.C_ON_SURFACE]
        val centerY = backRect.centerY()
        val chevronCx = backRect.left + 10 * d
        Ui.drawChevron(
            canvas, chevronCx, centerY, Ui.CHEVRON_LEFT, colors[Ui.C_ON_SURFACE_VARIANT],
            2.6f * d, 1.5f * d,
        )
        val label = "返回"
        val labelX = chevronCx + 6 * d
        canvas.drawText(
            Ui.ellipsis(button, label, backRect.right - labelX - 6 * d), labelX,
            Ui.baseline(button.ascent(), button.descent(), centerY), button,
        )
    }

    private fun drawCard(canvas: Canvas, colors: IntArray, d: Float, index: Int, y: Float) {
        val margin = 13 * d
        card.color = Ui.cardLowColor(context, colors)
        cardRect.set(margin, y, width - margin, y + rowHeight)
        val armed = index == armedFadeIndex
        val armedT = if (armed) armedProgress.coerceIn(0f, 1f) else 0f
        UiCard.draw(
            context, canvas, cardRect, card,
            if (armed) M3eMotion.blendColor(colors[Ui.C_OUTLINE], colors[Ui.C_ERROR], armedT)
            else colors[Ui.C_OUTLINE],
            d,
        )
        if (armed && armedT > 0f) {
            pressPaint.color = Ui.withAlpha(
                colors[Ui.C_ERROR], (34 * armedT).toInt().coerceIn(0, 255),
            )
            UiCard.fill(canvas, cardRect, pressPaint, d)
        } else if (index == pressedIndex) {
            pressPaint.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 28)
            UiCard.fill(canvas, cardRect, pressPaint, d)
        }
        canvas.save()
        Ui.clipSurface(context, canvas, cardRect, first = true, last = true)
    }

    private fun drawGroup(canvas: Canvas, colors: IntArray, d: Float, group: BookGroup, index: Int, y: Float) {
        drawCard(canvas, colors, d, index, y)
        val band = LibraryGeometry.bandInset(width, height, listTop, listBottom, y, y + rowHeight, d)
        val contentLeft = maxOf(band, 13 * d) + 14 * d
        val contentRight = width - maxOf(band, 13 * d) - 14 * d
        groupTitle.color = colors[Ui.C_ON_SURFACE]
        groupTitle.textSize = Ui.sp(context, 14.5f)
        groupTitle.typeface = Ui.TITLE_FACE
        val titleCenter = y + 22 * d
        canvas.drawText(
            Ui.ellipsis(groupTitle, group.name, contentRight - contentLeft - 12 * d),
            contentLeft, Ui.baseline(groupTitle.ascent(), groupTitle.descent(), titleCenter), groupTitle,
        )
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        small.textSize = Ui.sp(context, 10.5f)
        small.typeface = Ui.BODY_FACE
        val meta = "${group.bookmarks.size} 个书签"
        canvas.drawText(
            meta, contentLeft,
            Ui.baseline(small.ascent(), small.descent(), y + 45 * d), small,
        )
        Ui.drawChevron(
            canvas, contentRight - 6 * d, y + rowHeight / 2f, Ui.CHEVRON_RIGHT,
            colors[Ui.C_ON_SURFACE_VARIANT], 3.2f * d, 1.6f * d,
        )
        canvas.restore()
    }

    private fun drawBookmark(
        canvas: Canvas,
        colors: IntArray,
        d: Float,
        bookmark: Bookmark,
        index: Int,
        y: Float,
    ) {
        drawCard(canvas, colors, d, index, y)
        val band = LibraryGeometry.bandInset(width, height, listTop, listBottom, y, y + rowHeight, d)
        val textLeft = maxOf(band, 13 * d) + 14 * d
        val textRight = width - maxOf(band, 13 * d) - 14 * d
        val armed = index == armedFadeIndex
        val armedT = if (armed) armedProgress.coerceIn(0f, 1f) else 0f
        val titleCenter = y + 20 * d
        var titleRight = textRight
        if (armed) {
            small.textSize = Ui.sp(context, 10f)
            small.typeface = Ui.LABEL_FACE
            small.color = M3eMotion.blendColor(colors[Ui.C_PRIMARY], colors[Ui.C_ERROR], armedT)
            val warn = "再长按删除"
            val warnX = textRight - small.measureText(warn)
            canvas.drawText(warn, warnX, Ui.baseline(small.ascent(), small.descent(), titleCenter), small)
            titleRight = warnX - 8 * d
        } else {
            small.textSize = Ui.sp(context, 10f)
            small.typeface = Ui.LABEL_FACE
            small.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
            val percent = "${bookmark.percent}%"
            val pillHeight = 18 * d
            val pillWidth = small.measureText(percent) + 12 * d
            val pillLeft = textRight - pillWidth
            val pillTop = titleCenter - pillHeight / 2f
            chip.color = colors[Ui.C_PRIMARY_CONTAINER]
            canvas.drawRoundRect(
                pillLeft, pillTop, textRight, pillTop + pillHeight,
                pillHeight / 2f, pillHeight / 2f, chip,
            )
            canvas.drawText(
                percent, pillLeft + 6 * d,
                Ui.baseline(small.ascent(), small.descent(), titleCenter), small,
            )
            titleRight = pillLeft - 8 * d
        }

        val chapter = bookmark.title.takeUnless { it.trim { char -> char <= ' ' }.isEmpty() }
            ?: "第 ${bookmark.chapter + 1} 章"
        chapterTitle.color = colors[Ui.C_ON_SURFACE]
        chapterTitle.textSize = Ui.sp(context, 13.5f)
        chapterTitle.typeface = Ui.TITLE_FACE
        val titleWidth = titleRight - textLeft
        if (titleWidth > 0f) {
            canvas.drawText(
                Ui.ellipsis(chapterTitle, chapter, titleWidth),
                textLeft, Ui.baseline(chapterTitle.ascent(), chapterTitle.descent(), titleCenter), chapterTitle,
            )
        }
        val subWidth = textRight - textLeft
        if (subWidth > 0f) {
            snippet.color = colors[Ui.C_ON_SURFACE_VARIANT]
            snippet.textSize = Ui.sp(context, 10.5f)
            canvas.drawText(
                Ui.ellipsis(snippet, bookmark.snippet, subWidth),
                textLeft, Ui.baseline(snippet.ascent(), snippet.descent(), y + 41 * d), snippet,
            )
        }
        val percent = bookmark.percent.coerceIn(0, 100)
        if (percent > 0 || armed) {
            val barTop = y + rowHeight - 5 * d
            Ui.drawProgressBar(
                context, canvas, textLeft, barTop, textRight, barTop + 3 * d, percent / 100f,
                Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_STRONG),
                if (armed) M3eMotion.blendColor(colors[Ui.C_PRIMARY], colors[Ui.C_ERROR], armedT)
                else colors[Ui.C_PRIMARY],
            )
        }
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
                backPressed = selectedGroup != null && event.y < listTop && backRect.contains(event.x, event.y)
                downIndex = if (backPressed) -1 else indexAt(event.y)
                pressedIndex = downIndex
                if (selectedGroup != null && downIndex >= 0) handler.postDelayed(longPress, Ui.BOOKMARK_LONG_PRESS_MS)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (abs(dy) > 8 * d) {
                    dragged = true
                    pressedIndex = -1
                    handler.removeCallbacks(longPress)
                }
                if (dragged) {
                    scrollByAmount(dy * host.settings.current.touchGain)
                    downY = event.y
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                pressedIndex = -1
                if (dragged || longFired) {
                    invalidate()
                    return true
                }
                if (backPressed && event.y < listTop && backRect.contains(event.x, event.y)) {
                    onBack()
                    return true
                }
                val index = indexAt(event.y)
                if (index >= 0 && index == downIndex) {
                    val group = selectedGroup
                    if (group == null) openGroup(groups[index])
                    else open(group.name, group.bookmarks[index])
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                pressedIndex = -1
                invalidate()
            }
        }
        return true
    }

    private fun openGroup(group: BookGroup) {
        groupScroll = scroll
        model.select(group.name)
        scroll = 0
        cancelArmedAnimation()
        armedIndex = -1
        armedFadeIndex = -1
        armedProgress = 0f
        pressedIndex = -1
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
        val outerPosition = groupScroll
        host.openBookmarkPreview(name, bookmark.chapter, bookmark.offset) {
            host.setScreen(AllBookmarksView(host, groupName, position, outerPosition))
        }
    }

    private fun delete(name: String, bookmark: Bookmark) {
        model.remove(name, bookmark)
        Haptics.warning(context)
        cancelArmedAnimation()
        armedIndex = -1
        armedFadeIndex = -1
        armedProgress = 0f
        pressedIndex = -1
        handler.removeCallbacks(clearArmed)
        invalidate()
        Toast.makeText(context, "已删除书签", Toast.LENGTH_SHORT).show()
    }

    private fun arm(index: Int) {
        if (armedIndex != index) {
            armedIndex = index
            armedFadeIndex = index
            armedProgress = 0f
        }
        Haptics.warning(context)
        handler.removeCallbacks(clearArmed)
        handler.postDelayed(clearArmed, Ui.CONFIRM_TIMEOUT_MS)
        animateArmed(1f)
    }

    private fun disarm() {
        handler.removeCallbacks(clearArmed)
        // B3：滚动/超时立即撤销“长按再删”目标，视觉颜色用独立的 fadeIndex 平滑退出。
        val hadTarget = armedIndex >= 0
        armedIndex = -1
        if (!hadTarget || armedFadeIndex < 0) return
        animateArmed(0f)
    }

    private fun animateArmed(target: Float) {
        cancelArmedAnimation()
        if (!M3eMotion.enabled()) {
            armedProgress = target
            if (target <= 0f) {
                armedIndex = -1
                armedFadeIndex = -1
            }
            invalidate()
            return
        }
        if (armedProgress == target) {
            if (target <= 0f) {
                armedIndex = -1
                armedFadeIndex = -1
            }
            invalidate()
            return
        }
        armedAnimator = ValueAnimator.ofFloat(armedProgress, target).apply {
            duration = M3eMotion.STATE_TRANSITION_MS
            interpolator = M3eMotion.EMPHASIZED_INTERPOLATOR
            addUpdateListener {
                armedProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (armedAnimator !== animation) return
                    armedAnimator = null
                    if (target <= 0f) {
                        armedIndex = -1
                        armedFadeIndex = -1
                    }
                    invalidate()
                }
            })
            start()
        }
    }

    private fun cancelArmedAnimation() {
        val animator = armedAnimator
        armedAnimator = null
        animator?.cancel()
    }

    private fun scrollByAmount(amount: Float) {
        if (amount == 0f) return
        scroll = (scroll - amount).toInt().coerceIn(0, maxScroll())
        disarm()
        pressedIndex = -1
        invalidate()
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll.toFloat()
    override fun listFlingMaxScroll() = maxScroll()
    override fun setListFlingScroll(value: Int) {
        scroll = value.coerceIn(0, maxScroll())
        disarm()
        pressedIndex = -1
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return false
        var value = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        scrollByAmount(Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(value), event.eventTime)))
        return true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        cancelArmedAnimation()
        armedIndex = -1
        armedFadeIndex = -1
        armedProgress = 0f
        pressedIndex = -1
        super.onDetachedFromWindow()
    }

    override fun onBack(): Boolean {
        handler.removeCallbacks(longPress)
        handler.removeCallbacks(clearArmed)
        cancelArmedAnimation()
        armedIndex = -1
        armedFadeIndex = -1
        armedProgress = 0f
        pressedIndex = -1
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
