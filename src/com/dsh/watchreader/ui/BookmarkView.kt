package com.dsh.watchreader.ui

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.ui.reader.ReaderView
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
        textSize = Ui.sp(context, Ui.T_TITLE)
        typeface = Ui.TITLE_FACE
    }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 10.5f)
        typeface = Ui.BODY_FACE
    }
    private val rowTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 13.5f)
        typeface = Ui.TITLE_FACE
    }
    private val rowSub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 10.5f)
        typeface = Ui.BODY_FACE
    }
    private val button = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, 12f)
        typeface = Ui.LABEL_FACE
    }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val cardRect = RectF()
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
    private var pressedIndex = -1
    private var dragged = false
    private var longFired = false
    private var armedIndex = -1
    private var armedFadeIndex = -1
    private var armedProgress = 0f
    private var armedAnimator: ValueAnimator? = null
    private var addFillProgress = 0f
    private var addScale = 1f
    private var addStateAnimator: ValueAnimator? = null
    private var addBounceAnimator: ValueAnimator? = null
    private val clearArmed = Runnable {
        disarm()
    }
    private val longPress = Runnable {
        if (downIndex !in items.indices) return@Runnable
        longFired = true
        if (armedIndex == downIndex) {
            delete(downIndex)
        } else {
            arm(downIndex)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        addFillProgress = if (reader.bookmarkExists()) 1f else 0f
        model.refresh()
        renderState(model.state) {
            scroll = scroll.coerceIn(0, maxScroll())
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val d = Ui.unit(context)
        // 顶部添加按钮与书架保持 13dp 边距；高度 36dp，圆屏弧边按实际跨度内缩。
        val top = 54 * d
        val bottom = 90 * d
        val pad = maxOf(
            13 * d,
            LibraryGeometry.roundInset(w, h, top, 2 * d),
            LibraryGeometry.roundInset(w, h, bottom, 2 * d),
        )
        addRect.set(pad, top, w - pad, bottom)
        listTop = 96 * d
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
        canvas.drawText(
            heading, (w - title.measureText(heading)) / 2,
            Ui.baseline(title.ascent(), title.descent(), 25 * d), title,
        )
        canvas.drawText(
            count, (w - small.measureText(count)) / 2,
            Ui.baseline(small.ascent(), small.descent(), 44 * d), small,
        )

        drawAddButton(canvas, colors, d, w)

        canvas.save()
        canvas.clipRect(0f, listTop, w, listBottom)
        if (items.isEmpty()) {
            val empty = "还没有书签"
            val tip = "阅读菜单 → 书签 → 添加当前位置"
            small.textSize = Ui.sp(context, 10.5f)
            canvas.drawText(
                empty, (w - small.measureText(empty)) / 2,
                Ui.baseline(small.ascent(), small.descent(), listTop + 42 * d), small,
            )
            small.textSize = Ui.sp(context, 10f)
            canvas.drawText(
                tip, (w - small.measureText(tip)) / 2,
                Ui.baseline(small.ascent(), small.descent(), listTop + 60 * d), small,
            )
            small.textSize = Ui.sp(context, 10.5f)
        } else {
            for ((index, bookmark) in items.withIndex()) {
                val y = listTop - scroll + index * (rowHeight + gap)
                if (y + rowHeight < listTop || y > listBottom) continue
                drawRow(canvas, colors, d, bookmark, index, y)
            }
        }
        canvas.restore()
        Ui.drawScrollBlur(
            canvas, 0f, listTop, w, listBottom, colors[Ui.C_BG], scroll.toFloat(),
            maxScroll().toFloat(), Ui.scrollBlurEdge(context),
        )
    }

    private fun drawAddButton(canvas: Canvas, colors: IntArray, d: Float, w: Float) {
        val exists = reader.bookmarkExists()
        // 动画结束后立即对齐真实状态；退出页面再进入不会被旧进度锁住。
        if (addStateAnimator == null) {
            val target = if (exists) 1f else 0f
            if (addFillProgress != target) addFillProgress = target
        }
        val stateT = addFillProgress.coerceIn(0f, 1f)
        val radius = Ui.buttonRadius(context, addRect.height())
        val centerY = addRect.centerY()
        canvas.save()
        if (addScale != 1f) {
            canvas.scale(addScale, addScale, addRect.centerX(), centerY)
        }
        chip.color = M3eMotion.blendColor(colors[Ui.C_PRIMARY], colors[Ui.C_SURFACE_LOW], stateT)
        canvas.drawRoundRect(addRect, radius, radius, chip)
        if (stateT > 0.001f) {
            // 已存在书签时降级为低对比描边/次级容器态，并随状态渐变。
            outline.color = Ui.withAlpha(
                colors[Ui.C_OUTLINE], (Ui.OUTLINE_CARD * stateT).toInt().coerceIn(0, 255),
            )
            outline.strokeWidth = maxOf(1f, 0.8f * d)
            canvas.drawRoundRect(addRect, radius, radius, outline)
        }
        val label = if (exists) "已在此处" else "添加当前位置"
        button.textSize = Ui.sp(context, 12f)
        button.color = M3eMotion.blendColor(
            colors[Ui.C_ON_PRIMARY], colors[Ui.C_ON_SURFACE_VARIANT], stateT,
        )
        val labelWidth = button.measureText(label)
        val iconSize = if (exists) 0f else 10 * d
        val iconGap = if (exists) 0f else 5 * d
        val startX = addRect.centerX() - (labelWidth + iconSize + iconGap) / 2f
        if (!exists) {
            icon.color = button.color
            icon.strokeWidth = 1.8f * d
            val cx = startX + iconSize / 2f
            val arm = 4 * d
            canvas.drawLine(cx - arm, centerY, cx + arm, centerY, icon)
            canvas.drawLine(cx, centerY - arm, cx, centerY + arm, icon)
        }
        canvas.drawText(
            label, startX + iconSize + iconGap,
            Ui.baseline(button.ascent(), button.descent(), centerY), button,
        )
        canvas.restore()
    }

    private fun drawRow(canvas: Canvas, colors: IntArray, d: Float, bookmark: Bookmark, index: Int, y: Float) {
        val margin = 13 * d
        val left = margin
        val right = width - margin
        var bottom = y + rowHeight
        card.color = Ui.cardLowColor(context, colors)
        cardRect.set(left, y, right, bottom)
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

        val band = LibraryGeometry.bandInset(width, height, listTop, listBottom, y, bottom, d)
        val contentLeft = maxOf(band, margin) + 14 * d
        val contentRight = width - maxOf(band, margin) - 14 * d

        val chapter = bookmark.title.takeUnless { it.trim { char -> char <= ' ' }.isEmpty() }
            ?: book.chapterTitle(book.toDisplayPosition(bookmark.chapter, bookmark.offset).first)
                .takeUnless { it.trim { char -> char <= ' ' }.isEmpty() }
            ?: "第 ${bookmark.chapter + 1} 章"
        rowTitle.color = colors[Ui.C_ON_SURFACE]
        rowSub.color = colors[Ui.C_ON_SURFACE_VARIANT]

        val titleCenter = y + 20 * d
        val subCenter = y + 40 * d
        var titleRight = contentRight
        if (armed) {
            small.textSize = Ui.sp(context, 10f)
            small.typeface = Ui.LABEL_FACE
            small.color = M3eMotion.blendColor(colors[Ui.C_PRIMARY], colors[Ui.C_ERROR], armedT)
            val warn = "再长按删除"
            val warnX = contentRight - small.measureText(warn)
            canvas.drawText(warn, warnX, Ui.baseline(small.ascent(), small.descent(), titleCenter), small)
            titleRight = warnX - 8 * d
        } else {
            // 百分比改为 M3E 胶囊：primaryContainer 底 + onPrimaryContainer 字。
            small.textSize = Ui.sp(context, 10f)
            small.typeface = Ui.LABEL_FACE
            small.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
            val percent = "${bookmark.percent}%"
            val pillHeight = 18 * d
            val pillWidth = small.measureText(percent) + 12 * d
            val pillLeft = contentRight - pillWidth
            val pillTop = titleCenter - pillHeight / 2f
            chip.color = colors[Ui.C_PRIMARY_CONTAINER]
            canvas.drawRoundRect(
                pillLeft, pillTop, contentRight, pillTop + pillHeight,
                pillHeight / 2f, pillHeight / 2f, chip,
            )
            canvas.drawText(
                percent, pillLeft + 6 * d,
                Ui.baseline(small.ascent(), small.descent(), titleCenter), small,
            )
            titleRight = pillLeft - 8 * d
        }
        rowTitle.textSize = Ui.sp(context, 13.5f)
        rowTitle.typeface = Ui.TITLE_FACE
        val titleWidth = titleRight - contentLeft
        if (titleWidth > 0f) {
            canvas.drawText(
                Ui.ellipsis(rowTitle, chapter, titleWidth),
                contentLeft, Ui.baseline(rowTitle.ascent(), rowTitle.descent(), titleCenter), rowTitle,
            )
        }
        val subWidth = contentRight - contentLeft
        if (subWidth > 0f) {
            rowSub.textSize = Ui.sp(context, 10.5f)
            canvas.drawText(
                Ui.ellipsis(rowSub, bookmark.snippet, subWidth),
                contentLeft, Ui.baseline(rowSub.ascent(), rowSub.descent(), subCenter), rowSub,
            )
        }
        // 卡片底部细进度条：只在真正开始读过的书签上出现，避免未读行多出一个空轨道。
        val percent = bookmark.percent.coerceIn(0, 100)
        if (percent > 0 || armed) {
            val barTop = y + rowHeight - 5 * d
            val barBottom = barTop + 3 * d
            Ui.drawProgressBar(
                context, canvas, contentLeft, barTop, contentRight, barBottom, percent / 100f,
                Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_STRONG),
                if (armed) M3eMotion.blendColor(colors[Ui.C_PRIMARY], colors[Ui.C_ERROR], armedT)
                else colors[Ui.C_PRIMARY],
            )
        }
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
                pressedIndex = downIndex
                if (downIndex >= 0) handler.postDelayed(longPress, Ui.BOOKMARK_LONG_PRESS_MS)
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
                if (addRect.contains(event.x, event.y)) {
                    add()
                } else {
                    val bookmark = items.getOrNull(indexAt(event.y))
                    if (bookmark != null) {
                        reader.openBookmark(bookmark.chapter, bookmark.offset)
                        back.run()
                    }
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

    private fun add() {
        if (reader.bookmarkExists()) {
            Toast.makeText(context, "这里已经有书签了", Toast.LENGTH_SHORT).show()
            return
        }
        val added = reader.addBookmarkHere()
        if (added) {
            Haptics.tick(context)
            startAddFeedback()
        }
        model.refresh()
        invalidate()
        val message = if (added) "已添加书签" else "书签已满（最多 ${Limits.MAX_BOOKMARKS} 个）"
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    private fun delete(index: Int) {
        val bookmark = items.getOrNull(index) ?: return
        model.remove(bookmark)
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

    private fun startAddFeedback() {
        cancelAddFeedback()
        if (!M3eMotion.enabled()) {
            addFillProgress = 1f
            addScale = 1f
            invalidate()
            return
        }
        addStateAnimator = ValueAnimator.ofFloat(addFillProgress, 1f).apply {
            duration = M3eMotion.STATE_TRANSITION_MS
            interpolator = M3eMotion.EMPHASIZED_INTERPOLATOR
            addUpdateListener {
                addFillProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (addStateAnimator !== animation) return
                    addStateAnimator = null
                    invalidate()
                }
            })
            start()
        }
        addBounceAnimator = ValueAnimator.ofFloat(1f, 0.92f, 1.04f, 1f).apply {
            duration = M3eMotion.PROGRESS_MS + M3eMotion.PRESS_UP_MS
            interpolator = M3eMotion.EMPHASIZED_INTERPOLATOR
            addUpdateListener {
                addScale = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (addBounceAnimator !== animation) return
                    addBounceAnimator = null
                    addScale = 1f
                    invalidate()
                }
            })
            start()
        }
    }

    private fun cancelAddFeedback() {
        val fill = addStateAnimator
        addStateAnimator = null
        fill?.cancel()
        val bounce = addBounceAnimator
        addBounceAnimator = null
        bounce?.cancel()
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
        cancelAddFeedback()
        armedIndex = -1
        armedFadeIndex = -1
        armedProgress = 0f
        pressedIndex = -1
        super.onDetachedFromWindow()
    }

    override fun onBack(): Boolean {
        handler.removeCallbacks(longPress)
        back.run()
        return true
    }
}
