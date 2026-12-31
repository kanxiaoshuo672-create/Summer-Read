package com.dsh.watchreader.ui.reader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.OverScroller
import android.widget.Toast
import com.dsh.watchreader.Block
import github.summer_moon.dsh.R
import com.dsh.watchreader.Book
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.engine.ReaderChapterLayout
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.epub.EpubFootnote
import com.dsh.watchreader.epub.EpubLinkKind
import com.dsh.watchreader.epub.EpubLinkSpan
import com.dsh.watchreader.ui.Haptics
import com.dsh.watchreader.viewmodel.NextBookState
import com.dsh.watchreader.viewmodel.ReadingViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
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
    private val nextStates: StateFlow<NextBookState>,
    autoStart: Boolean, val readOnlyProgress: Boolean = false,
) : Screen(screenHost) {
    /** 合集续读信息可能晚于当前书到达，也可能在阅读中被清空，因此保持可变。 */
    private var nextBook: String? = nextStates.value.book?.name
    private var nextTitle: String? = nextStates.value.book?.title
    /** 后台查询是否已结束：false 时读到末尾要先等结果，不能直接说“最后一章”。 */
    private var nextLookupDone = nextStates.value.resolved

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
    private var txtChapterLimit = 0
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
    private var linkToken = 0
    private var footnoteToken = 0

    // ------------------------------------------------------------------ 自动滚动与合集续读
    private var autoOnReturn = false
    private var crownRemainder = 0f
    private var crownBoundaryRemainder = 0f
    private var lastCrownSpeedAdjust = 0L
    private var lastRotarySave = 0L
    private val originHint = ReaderOriginHint(
        uiHandler,
        { invalidate() },
        { x, y -> chrome.inOrigin(x, y, Ui.dp(context, 8f)) },
        { Haptics.click(context); returnToBookmarkOrigin() },
    )
    private var nextShown: Boolean = false
    /** 「下一本」按钮的绘制/点击区域；空矩形表示当前不显示。 */
    private val nextRect = RectF()
    private var nextText: String? = null
    private var nextDown = false
    private var nextTextPx = 0f

    /** 合集续读：按钮文案、3 秒倒计时和末尾等下一卷的短暂等待都在这里。 */
    private val nextPrompt = ReaderNextPrompt.using(uiHandler, object : ReaderNextPrompt.Host {
        override fun hasNext(): Boolean = nextBook != null
        override fun isNextResolved(): Boolean = nextLookupDone
        override fun openNext(auto: Boolean) = this@ReaderView.openNext(auto)
        override fun refreshReader() = invalidate()
        override fun reportNoNext() {
            Toast.makeText(context, "已经到最后一章了", Toast.LENGTH_SHORT).show()
        }
    })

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
            nextPrompt.prompt(true)
        }
    }

    private val autoScroll = ReaderAutoScroll(uiHandler, autoScrollHost)

    private var fadeAnim: ValueAnimator? = null

    init {
        small.typeface = Ui.LABEL_FACE
        // 合集自动续读：先把自动滚动状态置上，applyLayout 会接着 scheduleAuto。
        if (autoStart) model.setAuto(true)
        reloadPrefs()
        model.beginReading()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 附着窗口期间跟随宿主的下一卷状态；更新只影响“下一本”按钮。
        renderState(nextStates) { applyNextState(it) }
    }

    private fun applyNextState(state: NextBookState) {
        nextLookupDone = state.resolved
        val next = state.book
        if (nextBook == next?.name && nextTitle == next?.title) {
            // 书名没变，但“查询已结束”可能刚刚从等待变成“确实没有下一卷”。
            nextPrompt.acceptNext()
            return
        }
        nextBook = next?.name
        nextTitle = next?.title
        // 下一卷变化时取消旧倒计时，避免倒计时归零后打开一本已经过期的书；
        // 刚在末章末尾等过的，这里会接着开始 3 秒倒计时。
        nextPrompt.acceptNext()
        nextShown = false
        nextDown = false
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
        txtChapterLimit = preferences.txtChapterLimit
        unit = Ui.unit(context)
        nextTextPx = Ui.sp(context, 12f)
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
        val changed = fontSize != preferences.fontSize || linePct != preferences.lineSpacing || themeIndex != preferences.theme ||
            uiDpi != preferences.dpi || fontFace != preferences.fontFace || cleanText != preferences.cleanText ||
            pureReading != preferences.pureReading || txtChapterLimit != preferences.txtChapterLimit
        var remappedOffset = -1
        if (changed) {
            if (txtChapterLimit != preferences.txtChapterLimit) {
                val offset = charOffset()
                if (offset != Int.MAX_VALUE) remappedOffset = model.remapForLimit(offset, txtChapterLimit, preferences.txtChapterLimit)
            } else saveNow()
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
        if (remappedOffset >= 0) jumpAfterLayout(remappedOffset)
        else if (changed || chapterLayout == null) requestChapter()
        invalidate()
    }

    protected override fun swipeBackEnabled(): Boolean = false

    /** 阅读页继续遵循原有习惯保持亮屏；普通页面由系统屏幕超时控制。 */
    override fun keepScreenOn(): Boolean = true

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
        originHint.hide()
        val originOffset = model.restoreOrigin()
        stopAuto()
        autoOnReturn = false
        jumpAfterLayout(originOffset)
    }

    fun openBookmark(chapter: Int, offset: Int) {
        val targetOffset = model.visitBookmark(chapter, offset)
        stopAuto()
        autoOnReturn = false
        jumpAfterLayout(targetOffset)
    }

    fun openSearchResult(ch: Int, offset: Int, length: Int) {
        stopAuto()
        autoOnReturn = false
        model.highlightSearch(ch, offset, length)
        model.visitSearchResult(ch)
        jumpAfterLayout(offset)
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

    fun openChapter(chapter: Int, offset: Int = 0) {
        goToChapter(chapter, offset)
    }

    /**
     * 目录快滑确认：先保存真实阅读位置，再保护初始 origin 并跳转。
     * 自动滚屏返回规则保持不变，普通目录点按仍走 [openChapter]。
     */
    fun openChapterWithOrigin(chapter: Int, offset: Int = 0) {
        originHint.hide()
        saveNow()
        model.visitChapter(chapter)
        jumpAfterLayout(offset)
        originHint.show()
    }

    private fun goToChapter(chapter: Int, offset: Int) {
        originHint.hide()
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
        tp.color = colors[Ui.C_ON_SURFACE]
        tp.textSize = Ui.sp(context, fontSize.toFloat())
        val tf = Ui.readingFace(context)
        tp.typeface = tf
        tp.isSubpixelText = true
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        small.textSize = Ui.sp(context, 10.5f)
        label.color = colors[Ui.C_ON_SURFACE]
        label.textSize = Ui.sp(context, 12.5f)
        for (i in 1 until heads.size) {
            val p = heads[i]
            p.color = colors[Ui.C_ON_SURFACE]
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
        } else {
            // 末章再往后翻：进入合集续读，手动翻页进来不继承自动滚屏。
            Haptics.tick(context)
            nextPrompt.prompt(false)
        }
    }

    private fun openNext(auto: Boolean) {
        val target = nextBook ?: return
        nextPrompt.cancel()
        stopAuto()
        Haptics.tick(context)
        host.openBookAt(target, -1, 0, auto)
    }

    private fun nextLabel(): String {
        val suffix = nextTitle?.takeIf { it.isNotEmpty() }?.let { " · 《$it》" } ?: ""
        val remaining = nextPrompt.remaining
        return if (remaining > 0) "$remaining 秒后$suffix" else "下一本$suffix"
    }

    /**
     * 末章末尾的「下一本」：几何和文案在这里算好，交给 [drawNextButton] 画到画布上。
     *
     * 9.3.7 之前它是 MaterialButton 子 View + 手动 `layout()`：`setText` 或切可见性
     * 会触发 `requestLayout`，父布局按 `0×0` 的 LayoutParams 重新摆放它，于是按钮
     * 一边闪一边点不到（点按落到底下的翻页手势上）。
     */
    private fun updateNextButton() {
        val show = nextBook != null && chapterLayout != null && atBookEnd()
        nextShown = show
        if (!show) {
            nextRect.setEmpty()
            nextText = null
            nextDown = false
            return
        }
        val d = unit
        val buttonHeight = 40 * d
        val bottom = height - padBottom - 8 * d
        val top = bottom - buttonHeight
        val inset = Ui.roundScreenInset(width.toFloat(), height.toFloat(), (top + bottom) / 2f, 10 * d)
        val left = Math.round(inset)
        val right = Math.round(width - inset)
        if (right <= left) {
            nextRect.setEmpty()
            nextText = null
            return
        }
        nextRect.set(left.toFloat(), top, right.toFloat(), bottom)
        nextText = nextLabel()
    }

    private fun prevChapter() {
        if (chapterIndex() > 0) {
            goToChapter(chapterIndex() - 1, Int.MAX_VALUE)
        } else {
            Toast.makeText(context, "已经是第一章了", Toast.LENGTH_SHORT).show()
        }
    }

    protected override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        canvas.drawColor(colors[Ui.C_BG])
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
        val originAlpha = originHint.alpha()
        if (originAlpha > 0.005f) chrome.layoutPill(model.current.auto, model.autoSpeed(), width, height, padBottom, d, small)
        else chrome.drawPill(canvas, colors, d, model.current.auto, model.autoSpeed(), width, height, padBottom, small, panelPaint)
        updateNextButton()
        chrome.drawOrigin(canvas, colors, d, width, height, padBottom, nextRect,
            context.getString(R.string.return_origin_capsule), originAlpha)
        chrome.drawNext(canvas, colors, nextRect, nextText.orEmpty(), nextDown, nextTextPx, d)
        if (originHint.needsFrame()) postInvalidateOnAnimation()
    }

    private fun scrollTo(y: Float) {
        if (state.scrollTo(y)) invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (originHint.onTouch(event)) return true
        val onButton = nextShown && nextRect.contains(event.x, event.y)
        if (action == MotionEvent.ACTION_DOWN && onButton) {
            nextDown = true
            nextPrompt.cancel()
            invalidate()
            return true
        }
        if (nextDown) {
            // 按下之后不管手指滑到哪里都由按钮接管，避免误触发翻页/拖动。
            if (action == MotionEvent.ACTION_UP && onButton) {
                nextDown = false
                Haptics.click(context)
                openNext(false)
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                nextDown = false
            }
            invalidate()
            return true
        }
        return inputController.dispatch(event)
    }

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
        nextPrompt.cancel()
        originHint.hide()
        if (model.current.auto) stopAuto()
    }

    fun inputDown(event: MotionEvent) {
        nextPrompt.cancel()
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
        return ReaderGestureHandler.blocksPageTap(type)
    }

    private fun tap(x: Float, y: Float) {
        // Link hit-testing must happen before page/nav gestures so a small hyperlink
        // does not also turn the page. Coordinates here are relative to the content.
        val link = chapterLayout?.linkAt(x - padX, y - padTop + state.scrollY())
        if (link != null) {
            handleLink(link)
            return
        }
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

    private fun handleLink(link: EpubLinkSpan) {
        when (link.kind) {
            EpubLinkKind.EXTERNAL -> {
                val href = link.href.trim()
                val lower = href.lowercase(java.util.Locale.US)
                if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                    host.showMessage("暂不支持此链接")
                    return
                }
                stopAuto()
                Haptics.click(context)
                saveNow()
                host.openUrl(href)
            }
            EpubLinkKind.FOOTNOTE -> openFootnote(link)
            EpubLinkKind.SAME_CHAPTER, EpubLinkKind.INTERNAL -> openInternalLink(link)
            else -> host.showMessage("暂不支持此链接")
        }
    }

    private fun openInternalLink(link: EpubLinkSpan) {
        val target = link.targetChapter
        if (target !in 0 until book.chapterCount()) {
            host.showMessage("链接目标不可用")
            return
        }
        val fragment = link.targetFragment
        if (target == chapterIndex() && fragment.isNullOrEmpty()) return
        if (fragment.isNullOrEmpty()) {
            stopAuto()
            Haptics.click(context)
            goToChapter(target, 0)
            return
        }
        val epub = book as? EpubBook
        if (epub == null) {
            stopAuto()
            Haptics.click(context)
            goToChapter(target, 0)
            return
        }
        stopAuto()
        Haptics.click(context)
        val returnChapter = chapterIndex()
        val returnOffset = charOffset()
        saveNow()
        val token = ++linkToken
        launchWhileAttached {
            val resolved: Pair<Int, EpubFootnote?> = withContext(Dispatchers.IO) {
                try {
                    val chapter = epub.chapter(target)
                    val note = chapter.footnotes[fragment]
                    val offset = chapter.anchors[fragment] ?: 0
                    Pair(offset, note)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Pair(0, null)
                } catch (_: OutOfMemoryError) {
                    Pair(0, null)
                }
            }
            post {
                if (token != linkToken || !host.isCurrent(this@ReaderView)) return@post
                val note = resolved.second
                if (note != null) {
                    showFootnote(note, returnChapter, returnOffset)
                } else {
                    goToChapter(target, resolved.first)
                }
            }
        }
    }

    private fun openFootnote(link: EpubLinkSpan) {
        val target = link.targetChapter
        val id = link.footnoteTarget
        val epub = book as? EpubBook
        if (epub == null || target !in 0 until book.chapterCount() || id.isNullOrEmpty()) {
            host.showMessage("脚注内容不可用")
            return
        }
        stopAuto()
        Haptics.click(context)
        val returnChapter = chapterIndex()
        val returnOffset = charOffset()
        saveNow()
        val token = ++footnoteToken
        launchWhileAttached {
            val note = withContext(Dispatchers.IO) {
                try {
                    epub.chapter(target).footnotes[id]
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
            }
            post {
                if (token != footnoteToken || !host.isCurrent(this@ReaderView)) return@post
                if (note == null) {
                    host.showMessage("脚注内容不可用")
                } else {
                    showFootnote(note, returnChapter, returnOffset)
                }
            }
        }
    }

    private fun showFootnote(note: EpubFootnote, returnChapter: Int, returnOffset: Int) {
        host.setScreen(
            ReaderFootnoteView(
                host, this@ReaderView,
                note.copy(returnChapter = returnChapter, returnOffset = returnOffset),
            ),
        )
    }

    private fun pageStep(y: Float) {
        val layout = chapterLayout ?: return
        originHint.hide()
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
        nextPrompt.cancel()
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
        originHint.hide()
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
        nextPrompt.cancel()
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
        nextPrompt.cancel()
        stopAuto()
        saveNow()
        model.endSession()
        model.leaveReading()
        host.leaveReading()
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
        originHint.hide()
        nextPrompt.cancel()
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
        originHint.hide()
        nextPrompt.cancel()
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
