package com.dsh.watchreader.ui.reader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.OverScroller
import android.widget.Toast
import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.engine.ReaderChapterLayout
import com.dsh.watchreader.ui.Haptics
import com.dsh.watchreader.ui.M3eControls
import com.dsh.watchreader.viewmodel.NextBook
import com.dsh.watchreader.viewmodel.ReadingViewModel
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.sign
/**
 * 阅读页：Android View 生命周期、绘制调度与事件入口。
 *
 * 排版请求的异步协调、跳章缓冲在 [ReaderLayoutCoordinator]，进度换算在
 * [ReaderProgressState]。绘制仍在 [ReaderCanvasRenderer]/[ReaderChromeRenderer]，
 * 手势语义在 [ReaderGestureHandler]，指针追踪在 [ReaderInputController]，
 * 自动滚动时钟在 [ReaderAutoScroll]；这里只做调度与状态持有。
 */
internal class ReaderView(
    screenHost: ScreenHost,
    private val book: Book,
    private val model: ReadingViewModel,
    private val nextBooks: StateFlow<NextBook?>,
    autoStart: Boolean,
) : Screen(screenHost) {
    /** 合集续读信息可能晚于当前书到达，也可能在阅读中被清空，因此保持可变。 */
    private var nextBook: String? = nextBooks.value?.name
    private var nextTitle: String? = nextBooks.value?.title

    // ------------------------------------------------------------------ 绘制资源
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val heads: Array<TextPaint> = Array(7) { TextPaint(Paint.ANTI_ALIAS_FLAG) }
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // ------------------------------------------------------------------ 视口与设置缓存
    private var padX = 0
    private var padTop = 0
    private var padBottom = 0
    private var contentW = 0
    private var contentH = 0
    private var chapterLayout: ReaderChapterLayout? = null
    private var fontSize = 0
    private var linePct = 0
    private var themeIndex = 0
    private var uiDpi = 0
    private var fontFace = 0
    private var cleanText = false
    private var pureReading = false
    /** 当前缩放下 1dp 的像素数；绘制路径每帧都用，不能每次都查设置。 */
    private var unit = 1f

    // ------------------------------------------------------------------ 协作对象
    private val state = ReaderViewState()
    private val layoutCoordinator = ReaderLayoutCoordinator()
    private val progress = ReaderProgressState()
    private val chrome = ReaderChromeRenderer(context)
    private val scroller = OverScroller(context)
    private val inputController = ReaderInputController(this, scroller)
    private val renderer = ReaderCanvasRenderer()
    private var autoAtDown = false
    private var pillDown = false
    private val uiHandler = Handler(Looper.getMainLooper())
    private var longPress: Runnable? = null

    // ------------------------------------------------------------------ 自动滚动与合集续读
    private var autoOnReturn = false
    private var nextCountdown = -1
    private var crownRemainder = 0f
    private var crownBoundaryRemainder = 0f
    private var lastCrownSpeedAdjust = 0L
    private var lastRotarySave = 0L
    private var nextShown: Boolean = false
    private var nextLabelShown: String? = null
    private var nextLayoutW = -1
    private var nextLayoutH = -1
    private var nextLayoutPad = -1

    private val nextButton: MaterialButton = M3eControls.button(
        screenHost, "下一本", View.OnClickListener { openNext(false) },
    )

    private val autoScrollHost: ReaderAutoScroll.Host = object : ReaderAutoScroll.Host {
        override fun isAuto(): Boolean = model.current.auto

        override fun setAuto(active: Boolean) {
            model.setAuto(active)
        }
        override fun hasLayout(): Boolean = chapterLayout != null

        override fun speedPx(): Float = model.autoSpeed().toFloat()

        override fun totalHeight(): Int = chapterLayout?.totalHeight ?: 0

        override fun chapterIndex(): Int = this@ReaderView.chapterIndex()

        override fun chapterCount(): Int = book.chapterCount()

        override fun openChapter(index: Int) {
            goToChapter(index, 0)
        }

        override fun saveProgress() {
            save()
        }

        override fun invalidateReader() {
            invalidate()
        }

        override fun scrollY(): Float = state.scrollY()

        override fun setScrollY(value: Float) {
            state.scrollTo(value)
        }

        override fun maxScroll(): Int = state.maxScroll()

        override fun stopScrollAnimation() {
            scroller.forceFinished(true)
        }

        override fun onAutoStarted() {
            crownRemainder = 0f
            crownBoundaryRemainder = 0f
        }

        override fun onReachedEnd() {
            if (nextBook != null) {
                promptNext(true)
            } else {
                Toast.makeText(context, "已经是合集最后一本了", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val autoScroll = ReaderAutoScroll(uiHandler, autoScrollHost)

    /** 合集续读的 3 秒倒计时：每次 tick 刷新按钮文案，归零时打开下一本。 */
    private val nextCountdownTick = object : Runnable {
        override fun run() {
            if (nextBook == null) return
            if (nextCountdown <= 1) {
                openNext(true)
                return
            }
            nextCountdown--
            invalidate()
            uiHandler.postDelayed(this, 1000)
        }
    }

    private var fadeAnim: ValueAnimator? = null

    init {
        small.typeface = Ui.LABEL_FACE
        // 合集自动续读：先把自动滚动状态置上，applyLayout 会接着 scheduleAuto。
        if (autoStart) model.setAuto(true)
        nextButton.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(context, 12f))
        nextButton.setAllCaps(false)
        nextButton.setSingleLine(true)
        nextButton.setEllipsize(TextUtils.TruncateAt.END)
        nextButton.setGravity(Gravity.CENTER)
        nextButton.setMinHeight(0)
        nextButton.setMinWidth(0)
        nextButton.setInsetTop(0)
        nextButton.setInsetBottom(0)
        nextButton.setPadding(0, 0, 0, 0)
        nextButton.visibility = View.GONE
        addView(nextButton, FrameLayout.LayoutParams(0, 0))
        reloadPrefs()
        model.beginReading()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 附着窗口期间跟随宿主的下一卷状态；更新只影响“下一本”按钮。
        renderState(nextBooks) { applyNextBook(it) }
    }

    private fun applyNextBook(next: NextBook?) {
        if (nextBook == next?.name && nextTitle == next?.title) return
        nextBook = next?.name
        nextTitle = next?.title
        // 下一卷变化时取消旧倒计时，避免倒计时归零后打开一本已经过期的书。
        cancelNextCountdown()
        nextShown = false
        nextLabelShown = null
        if (next == null && nextButton.visibility != View.GONE) nextButton.visibility = View.GONE
        invalidate()
    }

    private fun reloadPrefs() {
        val preferences = model.preferences
        fontSize = preferences.fontSize
        linePct = preferences.lineSpacing
        themeIndex = preferences.theme
        uiDpi = preferences.dpi
        fontFace = preferences.fontFace
        cleanText = preferences.cleanText
        pureReading = preferences.pureReading
        unit = Ui.unit(context)
    }

    private fun metrics(w: Int, h: Int) {
        val value = ReaderGeometry.metrics(w, h, unit)
        padX = value.padX
        padTop = value.padTop
        padBottom = value.padBottom
        contentW = value.contentW
        contentH = value.contentH
    }

    protected override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        saveNow()
        metrics(w, h)
        chrome.buildArc(w, h, unit)
        requestChapter()
    }

    override fun onShown() {
        model.startSession()
        val preferences = model.preferences
        val changed = fontSize != preferences.fontSize ||
            linePct != preferences.lineSpacing ||
            themeIndex != preferences.theme ||
            uiDpi != preferences.dpi ||
            fontFace != preferences.fontFace ||
            cleanText != preferences.cleanText ||
            pureReading != preferences.pureReading
        if (changed) {
            saveNow()
            reloadPrefs()
            if (width > 0 && height > 0) {
                metrics(width, height)
                chrome.buildArc(width, height, unit)
            }
        }
        host.applyBrightness()
        if (autoOnReturn) {
            autoOnReturn = false
            startAuto()
        }
        if (changed || chapterLayout == null) requestChapter()
        invalidate()
    }

    protected override fun swipeBackEnabled(): Boolean = false

    fun chapterIndex(): Int = model.current.chapter

    /** 同包 UI（搜索、菜单字数）通过该访问器复用阅读页的 BookLease。 */
    internal fun readingModel(): ReadingViewModel = model

    /** 阅读菜单用：跳到上一章/下一章并留在阅读页。 */
    fun menuPrevChapter() {
        prevChapter()
    }

    fun menuNextChapter() {
        nextChapter()
    }

    fun percentNow(): Int = percent()

    fun bookReadingSeconds(): Int = model.readingSeconds()

    fun bookmarkCount(): Int = model.bookmarkCount()

    fun bookmarkExists(): Boolean = model.bookmarkExists(charOffset())

    fun addBookmarkHere(): Boolean {
        val offset = charOffset()
        return offset != Int.MAX_VALUE && model.addBookmark(offset, bookmarkSnippet())
    }

    fun hasBookmarkOrigin(): Boolean = model.hasOrigin()

    fun returnToBookmarkOrigin() {
        if (!hasBookmarkOrigin()) return
        val originOffset = model.restoreOrigin()
        stopAuto()
        autoOnReturn = false
        jumpAfterLayout(originOffset)
    }

    fun openBookmark(chapter: Int, offset: Int) {
        model.visitBookmark(chapter, charOffset())
        stopAuto()
        autoOnReturn = false
        jumpAfterLayout(offset)
    }

    fun openSearchResult(ch: Int, offset: Int, length: Int) {
        stopAuto()
        autoOnReturn = false
        model.highlightSearch(ch, offset, length)
        openBookmark(ch, offset)
    }

    /** 当前位置往后取一小段正文，去掉换行，作为书签摘录。 */
    internal fun bookmarkSnippet(): String {
        val layout = chapterLayout ?: return book.chapterTitle(chapterIndex())
        val blocks = layout.blocks
        val off = charOffset()
        val sb = StringBuilder()
        for (i in blocks.indices) {
            val b = blocks[i]
            if (b.type != Block.TEXT && b.type != Block.HEADING) continue
            val text: CharSequence = b.text ?: ""
            val start = layout.blockOffset(i)
            if (off < start + text.length) {
                val local = Math.max(0, Math.min(off - start, text.length))
                sb.append(text, local, text.length)
                var j = i + 1
                while (j < blocks.size && sb.length < 34) {
                    val nb = blocks[j]
                    if (nb.type == Block.TEXT || nb.type == Block.HEADING) {
                        nb.text?.let { sb.append(' ').append(it) }
                    }
                    j++
                }
                break
            }
        }
        var s = sb.toString().replace(Regex("[\\s\\u3000]+"), " ").trim()
        if (s.isEmpty()) s = book.chapterTitle(chapterIndex())
        if (s.length > 32) s = s.substring(0, 32) + "…"
        return s
    }

    internal fun setAutoOnReturn(on: Boolean) {
        autoOnReturn = on
    }

    fun openChapter(chapter: Int) {
        goToChapter(chapter, 0)
    }

    private fun goToChapter(chapter: Int, offset: Int) {
        saveNow()
        model.selectChapter(chapter)
        jumpAfterLayout(offset)
    }

    private fun jumpAfterLayout(offset: Int) {
        model.deferJump(offset)
        layoutCoordinator.bufferJump(offset)
        chapterLayout = null
        state.beginJump()
        requestChapter()
    }

    private fun paints() {
        val colors = Ui.palette(context)
        tp.color = colors[1]
        tp.textSize = Ui.sp(context, fontSize.toFloat())
        val tf = Ui.readingFace(context)
        tp.typeface = tf
        tp.isSubpixelText = true
        small.color = colors[2]
        small.textSize = Ui.sp(context, 10.5f)
        label.color = colors[1]
        label.textSize = Ui.sp(context, 12.5f)
        for (i in 1 until heads.size) {
            val p = heads[i]
            p.color = colors[1]
            p.textSize = Ui.sp(context, fontSize * (if (i <= 2) 1.35f else if (i <= 4) 1.18f else 1.08f))
            p.typeface = Typeface.create(tf, Typeface.BOLD)
            p.isSubpixelText = true
        }
    }

    private fun requestChapter() {
        if (!isAttachedToWindow || host.currentScreen !== this || contentW <= 0) return
        val token = layoutCoordinator.beginRequest()
        state.beginLayoutRequest()
        chapterLayout = null
        scroller.forceFinished(true)
        autoScroll.cancel()
        paints()
        model.requestLayout(
            contentW, contentH, unit, Ui.palette(context)[Ui.C_PRIMARY_CONTAINER],
            tp, heads, linePct, cleanText,
        ) { layout -> applyLayout(token, layout) }
        invalidate()
    }

    private fun applyLayout(token: Int, layout: ReaderChapterLayout?) {
        if (!isAttachedToWindow || host.currentScreen !== this) return
        if (!layoutCoordinator.consumeApply(token)) return
        if (layout == null) {
            state.failLayout()
            stopAuto()
            invalidate()
            return
        }
        val offset = layoutCoordinator.consumeJumpOffset(model.current.offset)
        chapterLayout = layout
        state.applyLayout(layout.maxScroll, progress.targetScroll(layout, offset))
        model.onLayoutPositioned(progressOffset())
        if (state.consumeFadeOnLayout()) fadeIn()
        if (model.current.auto) scheduleAuto()
        invalidate()
    }

    private fun charOffset(): Int {
        val layout = chapterLayout
        return if (layout == null) model.current.offset else layout.charOffsetAt(state.scrollY())
    }

    private fun atBookEnd(): Boolean =
        progress.atBookEnd(chapterLayout, chapterIndex(), book.chapterCount(), state.scrollY(), state.maxScroll())

    /** 进度/续读用的位置：读到末章末尾时记成末章末尾，重新打开仍停在全书末尾。 */
    private fun progressOffset(): Int {
        val layout = chapterLayout ?: return model.current.offset
        val atEnd = atBookEnd()
        return progress.progressOffset(layout, state.scrollY(), model.current.offset, atEnd)
    }

    private fun percent(): Int {
        val atEnd = atBookEnd()
        return model.percent(progressOffset(), atEnd)
    }

    /** 滚动等高频路径：异步 apply，主线程不等磁盘。 */
    private fun save() {
        val layout = chapterLayout ?: return
        val atEnd = atBookEnd()
        model.save(progress.progressOffset(layout, state.scrollY(), model.current.offset, atEnd), atEnd)
    }

    /** 生命周期/切章/退书：同步 commit，保证随后离开也不丢进度。 */
    private fun saveNow() {
        val layout = chapterLayout ?: return
        val atEnd = atBookEnd()
        model.saveDurable(progress.progressOffset(layout, state.scrollY(), model.current.offset, atEnd), atEnd)
    }

    private fun fadeIn() {
        fadeAnim?.cancel()
        val animator = ValueAnimator.ofFloat(0f, 1f)
        fadeAnim = animator
        animator.duration = 200
        animator.addUpdateListener { animation ->
            state.setFadeAlpha(animation.animatedValue as Float)
            invalidate()
        }
        animator.start()
    }

    private fun startAuto() {
        autoScroll.start()
    }

    private fun scheduleAuto() {
        autoScroll.schedule()
    }

    private fun stopAuto() {
        autoScroll.stop()
        model.flushAutoSpeed()
    }

    private fun nextChapter() {
        if (chapterIndex() + 1 < book.chapterCount()) {
            goToChapter(chapterIndex() + 1, 0)
        } else if (nextBook != null) {
            promptNext(false)
        } else {
            Toast.makeText(context, "已经到最后一章了", Toast.LENGTH_SHORT).show()
        }
    }

    /** 自动滚屏停在末章末尾时进入 3 秒倒计时；手动翻到末尾只亮按钮、不自动切。 */
    private fun promptNext(autoAdvance: Boolean) {
        if (nextBook == null) return
        cancelNextCountdown()
        Haptics.tick(context)
        if (autoAdvance) {
            nextCountdown = 3
            uiHandler.postDelayed(nextCountdownTick, 1000)
        }
        invalidate()
    }

    private fun cancelNextCountdown() {
        uiHandler.removeCallbacks(nextCountdownTick)
        nextCountdown = -1
    }

    private fun openNext(auto: Boolean) {
        val target = nextBook ?: return
        cancelNextCountdown()
        stopAuto()
        Haptics.tick(context)
        host.openBookAt(target, -1, 0, auto)
    }

    private fun nextLabel(): String {
        val title = nextTitle
        val suffix = if (title.isNullOrEmpty()) "" else " · 《" + title + "》"
        return if (nextCountdown > 0) "$nextCountdown 秒后$suffix" else "下一本$suffix"
    }

    /**
     * 末章末尾显示 M3E 填充按钮；宽度按圆屏弦长收敛，位置在自动滚屏胶囊上方。
     *
     * 这里在 onDraw 里被调用，只有显示状态/文案/尺寸真的变化时才重新 measure+layout，
     * 滚动帧不再每帧给子 View 做一次布局。
     */
    private fun updateNextButton() {
        val show = nextBook != null && chapterLayout != null && atBookEnd()
        val label = if (show) nextLabel() else null
        if (show == nextShown && sameLabel(label) && width == nextLayoutW &&
            height == nextLayoutH && padBottom == nextLayoutPad
        ) {
            return
        }
        nextShown = show
        nextLabelShown = label
        nextLayoutW = width
        nextLayoutH = height
        nextLayoutPad = padBottom
        if (!show) {
            if (nextButton.visibility != View.GONE) nextButton.visibility = View.GONE
            return
        }
        if (label != null && !label.contentEquals(nextButton.text)) nextButton.text = label
        if (nextButton.visibility != View.VISIBLE) nextButton.visibility = View.VISIBLE
        val d = unit
        val buttonHeight = 40 * d
        val bottom = height - padBottom - 8 * d
        val top = bottom - buttonHeight
        val inset = Ui.roundScreenInset(width.toFloat(), height.toFloat(), (top + bottom) / 2f, 10 * d)
        val left = Math.round(inset)
        val right = Math.round(width - inset)
        if (right <= left) return
        nextButton.measure(
            View.MeasureSpec.makeMeasureSpec(right - left, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Math.round(buttonHeight), View.MeasureSpec.EXACTLY),
        )
        nextButton.layout(left, Math.round(top), right, Math.round(bottom))
    }

    private fun sameLabel(label: String?): Boolean =
        if (label == null) nextLabelShown == null else label == nextLabelShown

    private fun prevChapter() {
        if (chapterIndex() > 0) {
            goToChapter(chapterIndex() - 1, Int.MAX_VALUE)
        } else {
            Toast.makeText(context, "已经是第一章了", Toast.LENGTH_SHORT).show()
        }
    }

    protected override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        canvas.drawColor(colors[0])
        val d = unit

        val layout = chapterLayout
        if (layout != null) {
            renderer.drawBody(
                this, canvas, colors, d, padX, padTop, padBottom, contentW, contentH,
                state.scrollY(), state.maxScroll(), state.fadeAlpha(), layout, small, label, panelPaint,
            )
        } else if (state.layoutPending() || state.layoutFailed()) {
            chrome.drawStatus(canvas, colors, width, height, state.layoutFailed(), small)
        }

        // 纯净阅读只保留正文：不画上缘章节名和侧边进度/时间，自动滚屏胶囊仍保留。
        if (!pureReading) {
            // 章节名最后画，长标题被省略后不会再被正文或顶部渐隐藏住。
            chrome.drawChapterTitle(canvas, colors, d, book.chapterTitle(chapterIndex()))
            chrome.drawSide(canvas, colors, d, width, height, percent(), small)
        }
        chrome.drawPill(
            canvas, colors, d, model.current.auto,
            model.autoSpeed(), width, height, padBottom, small, panelPaint,
        )
        updateNextButton()
    }

    private fun scrollTo(y: Float) {
        if (state.scrollTo(y)) invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = inputController.dispatch(event)

    // ------------------------------------------------------------------ 供同包 Java 协作类调用（ReaderInputController / ReaderCanvasRenderer）
    fun readerContext(): Context = context

    fun dragSlop(): Float = Ui.dp(context, ReaderGeometry.dragSlopDp(pillDown))

    fun inputReady(): Boolean = chapterLayout != null

    fun inputScroll(): Float = state.scrollY()

    fun inputMaxScroll(): Int = state.maxScroll()

    fun inputTouchGain(): Float = model.preferences.touchGain

    fun inputChapterSlop(): Float = Ui.dp(context, 36f)

    fun inputSetScroll(value: Float) {
        state.scrollTo(value)
        invalidate()
    }

    fun inputDragStarted() {
        removeLongPress()
        cancelNextCountdown()
        if (model.current.auto) stopAuto()
    }

    fun inputDown(event: MotionEvent) {
        cancelNextCountdown()
        autoAtDown = model.current.auto
        pillDown = inPill(event.x, event.y)
        val action = Runnable {
            val was = model.current.auto
            stopAuto()
            Haptics.tick(context)
            host.setScreen(ReaderMenuView(host, this, book, was))
        }
        longPress = action
        uiHandler.postDelayed(action, Ui.READER_LONG_PRESS_MS)
    }

    fun inputTapOrHold(event: MotionEvent) {
        val pillAtDown = pillDown
        val inPillAtUp = inPill(event.x, event.y)
        val wasAuto = autoAtDown
        autoAtDown = false
        pillDown = false
        removeLongPress()
        val pill = ReaderGestureHandler.pill(pillAtDown, inPillAtUp, wasAuto)
        if (pill != ReaderGestureHandler.PillAction.NONE) {
            if (pill == ReaderGestureHandler.PillAction.START_AUTO) startAuto() else stopAuto()
            Haptics.click(context)
        } else if (wasAuto) {
            if (model.current.auto) stopAuto()
        } else {
            tap(event.x, event.y)
        }
    }

    fun inputOverscroll(amount: Float) {
        if (ReaderGestureHandler.overscroll(amount) == ReaderGestureHandler.OverscrollAction.PREV_CHAPTER) {
            prevChapter()
        } else {
            nextChapter()
        }
    }

    fun inputFinished() {
        autoAtDown = false
        pillDown = false
        save()
    }
    fun inputCancelled() {
        removeLongPress()
        if (autoAtDown && model.current.auto) stopAuto()
        autoAtDown = false
        pillDown = false
    }

    private fun removeLongPress() {
        longPress?.let { uiHandler.removeCallbacks(it) }
    }

    /** 自动滚屏胶囊的点击判定，额外留 8dp 容差。 */
    private fun inPill(x: Float, y: Float): Boolean = chrome.inPill(x, y, Ui.dp(context, 8f))

    private fun navTargetAt(x: Float, y: Float): ReaderGestureHandler.NavTarget {
        val layout = chapterLayout ?: return ReaderGestureHandler.NavTarget.NONE
        if (x < padX || x > padX + contentW) return ReaderGestureHandler.NavTarget.NONE
        val contentY = y - padTop + state.scrollY()
        val index = layout.findFirst(contentY)
        if (index < 0 || index >= layout.blocks.size) return ReaderGestureHandler.NavTarget.NONE
        val block = layout.blocks[index]
        val blockTop = layout.top(index).toFloat()
        if (contentY < blockTop || contentY > blockTop + block.height) {
            return ReaderGestureHandler.NavTarget.NONE
        }
        return when (block.type) {
            Block.NAV_PREV -> ReaderGestureHandler.NavTarget.PREV
            Block.NAV_NEXT -> ReaderGestureHandler.NavTarget.NEXT
            else -> ReaderGestureHandler.NavTarget.NONE
        }
    }

    private fun blockedNavOrEndAt(y: Float): Boolean {
        val layout = chapterLayout ?: return false
        val contentY = y - padTop + state.scrollY()
        val index = layout.findFirst(contentY)
        if (index < 0 || index >= layout.blocks.size) return false
        val type = layout.blocks[index].type
        return type == Block.NAV_PREV || type == Block.NAV_NEXT || type == Block.END
    }

    private fun tap(x: Float, y: Float) {
        val nav = navTargetAt(x, y)
        val action = ReaderGestureHandler.tap(
            state.layoutFailed(), chapterLayout != null, nav,
            model.preferences.tapToPage, blockedNavOrEndAt(y),
            y > height / 2f,
        )
        when (action) {
            ReaderGestureHandler.TapAction.RETRY -> requestChapter()
            ReaderGestureHandler.TapAction.PREV_CHAPTER -> {
                stopAuto()
                Haptics.click(context)
                prevChapter()
            }
            ReaderGestureHandler.TapAction.NEXT_CHAPTER -> {
                stopAuto()
                Haptics.click(context)
                nextChapter()
            }
            ReaderGestureHandler.TapAction.PAGE_FORWARD -> pageStep(height - 1f)
            ReaderGestureHandler.TapAction.PAGE_BACK -> pageStep(0f)
            else -> Unit
        }
    }

    private fun pageStep(y: Float) {
        val layout = chapterLayout ?: return
        stopAuto()
        scroller.forceFinished(true)
        val forward = y > height / 2f
        val scrollY = state.scrollY()
        val maxScroll = state.maxScroll()
        val distance = layout.pageDistance(scrollY, forward)
        if (forward) {
            if (scrollY >= maxScroll) {
                nextChapter()
            } else {
                scroller.startScroll(0, scrollY.toInt(), 0, distance, 220)
                invalidate()
            }
        } else {
            if (scrollY <= 0) {
                prevChapter()
            } else {
                scroller.startScroll(0, scrollY.toInt(), 0, distance, 220)
                invalidate()
            }
        }
        Haptics.tick(context)
        save()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            state.scrollTo(scroller.currY.toFloat())
            if (scroller.isFinished) save()
            invalidate()
        }
        super.computeScroll()
    }

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var rawDelta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (rawDelta == 0f) rawDelta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (rawDelta == 0f || !rawDelta.isFinite()) return false
        val v = model.preferences.crownDelta(rawDelta)
        if (model.current.auto) {
            if (crownRemainder * v < 0) crownRemainder = 0f
            crownRemainder += v * (model.preferences.crownSensitivity / 100f)
            val steps = (crownRemainder / 4f).toInt()
            if (steps != 0) {
                crownRemainder -= steps * 4f
                val now = SystemClock.uptimeMillis()
                if (now - lastCrownSpeedAdjust >= 80L) {
                    lastCrownSpeedAdjust = now
                    if (model.adjustRotarySpeed(steps.sign)) {
                        Haptics.tick(context)
                        invalidate()
                    }
                }
            }
            return true
        }
        scroller.forceFinished(true)
        if (chapterLayout == null) return true
        val step = Ui.dp(context, model.preferences.crownScrollDp(rawDelta))
        val atEnd = v > 0 && state.scrollY() >= state.maxScroll()
        val atStart = v < 0 && state.scrollY() <= 0
        if (atEnd || atStart) {
            crownBoundaryRemainder += v.sign
            if (abs(crownBoundaryRemainder) >= 4f) {
                if (crownBoundaryRemainder > 0) nextChapter() else prevChapter()
                crownBoundaryRemainder = 0f
            }
        } else {
            crownBoundaryRemainder = 0f
            scrollTo(state.scrollY() + step)
        }
        // 表冠每格一次事件：进度按 300ms 节流，离开阅读页时仍会同步 commit。
        val nowSave = SystemClock.uptimeMillis()
        if (nowSave - lastRotarySave >= ROTARY_SAVE_MS) {
            lastRotarySave = nowSave
            save()
        }
        return true
    }

    override fun handleKey(code: Int): Boolean {
        when (code) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT,
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                pageStep(height - 1f)
                return true
            }
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS,
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                pageStep(0f)
                return true
            }
        }
        return false
    }

    internal fun leaveToLibrary() {
        cancelNextCountdown()
        stopAuto()
        saveNow()
        model.endSession()
        model.leaveReading()
        host.showLibrary()
    }

    override fun onBack(): Boolean {
        leaveToLibrary()
        return true
    }

    private fun cancelInput() {
        removeLongPress()
        inputController.cancel()
        scroller.forceFinished(true)
    }

    override fun onPause() {
        cancelNextCountdown()
        cancelInput()
        stopAuto()
        saveNow()
        model.endSession()
        model.cancelLayout()
        layoutCoordinator.cancel()
        state.cancelLayoutRequest()
    }

    override fun onResume() {
        model.startSession()
        if (chapterLayout == null && !state.layoutPending() && !state.layoutFailed()) requestChapter()
    }

    protected override fun onDetachedFromWindow() {
        cancelNextCountdown()
        cancelInput()
        stopAuto()
        saveNow()
        model.endSession()
        model.cancelLayout()
        layoutCoordinator.cancel()
        state.cancelLayoutRequest()
        // 长按、自动滚屏等回调都挂在这个 Handler 上；脱离窗口后不能留下待执行任务。
        uiHandler.removeCallbacksAndMessages(null)
        fadeAnim?.cancel()
        fadeAnim = null
        state.resetFade()
        super.onDetachedFromWindow()
    }

    private companion object {
        /** 表冠滚动时进度的最短落盘间隔；离开页面/切章仍会同步 commit。 */
        const val ROTARY_SAVE_MS = 300L
    }
}
