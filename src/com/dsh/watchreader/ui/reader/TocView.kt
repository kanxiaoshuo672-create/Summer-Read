package com.dsh.watchreader.ui.reader

import com.dsh.watchreader.Book
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.UiCard
import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.ui.Haptics
import com.dsh.watchreader.ui.CrownScrollAccelerator
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

/** One TOC row; EPUB anchor rows carry a fragment but never a new progress coordinate. */
internal data class TocDisplayItem(
    val title: String,
    val chapter: Int,
    val offset: Int,
    val fragment: String?,
    val isVolume: Boolean = false,
    val volumeId: Int = -1,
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
            TocDisplayItem(
                title = book.chapterTitle(index),
                chapter = index,
                offset = 0,
                fragment = null,
                isVolume = book.isVolumeHeader(index),
                volumeId = book.chapterVolumeIndex(index),
            )
        }
    }

    /** 折叠卷只保留卷标题行，隐藏其后的章节行；未分卷项始终显示。 */
    fun visible(
        items: List<TocDisplayItem>,
        collapsedVolumes: Set<Int>,
    ): List<TocDisplayItem> {
        if (collapsedVolumes.isEmpty()) return items
        return items.filter { item ->
            item.isVolume || item.volumeId < 0 || item.volumeId !in collapsedVolumes
        }
    }

    /**
     * 当前章节被折叠时高亮所在卷的标题行；卷标题自身、卷内章节和未分卷章节
     * 都优先按章节行精确命中。
     */
    fun highlightIndex(
        visible: List<TocDisplayItem>,
        all: List<TocDisplayItem>,
        current: Int,
    ): Int {
        visible.indexOfFirst { it.chapter == current }.takeIf { it >= 0 }?.let { return it }
        val currentVolume = all.firstOrNull { it.chapter == current }?.volumeId ?: -1
        if (currentVolume >= 0) {
            visible.indexOfFirst { it.isVolume && it.volumeId == currentVolume }
                .takeIf { it >= 0 }?.let { return it }
        }
        return 0
    }
}

/** 目录：滚动列表，点章节或 EPUB 锚点跳转，并支持双侧长按快滑。 */
internal open class TocView(
    host: ScreenHost,
    private val book: Book?,
    private val current: Int,
    private val cb: Callback?,
    private val back: Screen,
    /** 快滑确认使用独立的 Origin 回调；普通目录点按仍只走 [cb]。 */
    private val scrubCb: Callback? = null,
) : Screen(host) {
    fun interface Callback {
        fun onPick(chapter: Int, offset: Int)
    }

    private data class Press(
        val pointerId: Int,
        val side: Int,
        val downX: Float,
        val downY: Float,
    )

    private val allEntries = TocItems.from(book)
    private val collapsedVolumes = HashSet<Int>()
    private var entries = TocItems.visible(allEntries, collapsedVolumes)
    private val anchored = (book as? EpubBook)?.tocItems()?.isNotEmpty() == true
    private val volumeCount = allEntries.count { it.isVolume }
    private val chapterCount = allEntries.size - volumeCount
    private val tocCountLabel = when {
        anchored -> "${allEntries.size} 项"
        volumeCount > 0 -> "$volumeCount 卷 · $chapterCount 章"
        else -> "$chapterCount 章"
    }
    private var highlight = TocItems.highlightIndex(entries, allEntries, current)
    private var pickToken = 0

    private val item = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val volumeText = TextPaint(Paint.ANTI_ALIAS_FLAG)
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
    private var downRow = -1

    private val handler = Handler(Looper.getMainLooper())
    private var guideTickScheduled = false
    private val guideTick = Runnable {
        guideTickScheduled = false
        invalidate()
    }
    private var candidate: Press? = null
    private var candidateX = 0f
    private var candidateY = 0f
    private var idleTrack: Press? = null
    private var idleTapPointer = -1
    private var idleTapX = 0f
    private var idleTapY = 0f
    private var idleTapDownTime = 0L

    private var scrubState = ChapterScrubState(entries.size, highlight)
    private var scrubOverlay = ChapterScrubOverlay(context, scrubState)
    private var labelIndex = -1
    private var labelText = ""
    private var percentIndex = -1
    private var percentValue = 0

    /** 任何新的目录选择/取消都让旧异步锚点解析失效，避免迟到回调抢占页面。 */
    private fun supersedePicks() {
        pickToken++
    }

    init {
        val d = Ui.unit(context)
        rowH = 54 * d
        listTop = 58 * d
        head.textSize = Ui.sp(context, Ui.T_TITLE)
        head.typeface = Ui.TITLE_FACE
        item.textSize = Ui.sp(context, Ui.T_BODY)
        item.typeface = Ui.LABEL_FACE
        volumeText.textSize = Ui.sp(context, 12f)
        volumeText.typeface = Ui.LABEL_FACE
        small.textSize = Ui.sp(context, 10.5f)
        small.typeface = Ui.BODY_FACE
        scroll = Math.max(0f, (highlight - 2) * rowH).toInt()
    }

    private val longPress = Runnable { triggerLongPress() }

    private var metricsCache: ChapterScrubGeometry.Metrics? = null

    private fun metrics(): ChapterScrubGeometry.Metrics {
        val unit = Ui.unit(context)
        val cached = metricsCache
        if (cached != null && cached.width == width && cached.height == height &&
            cached.listTop == listTop && cached.listBottom == listBottom &&
            cached.scroll == scroll && cached.rowH == rowH && cached.unit == unit &&
            cached.itemCount == entries.size
        ) return cached
        return ChapterScrubGeometry.metrics(
            width, height, listTop, listBottom, scroll, rowH, unit, entries.size,
        ).also { metricsCache = it }
    }

    private fun scheduleGuideTick() {
        if (guideTickScheduled) return
        guideTickScheduled = true
        handler.postDelayed(guideTick, GUIDE_FRAME_MS)
    }

    private fun dist(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

    private fun maxScroll(): Int =
        Math.max(0, (entries.size * rowH - (listBottom - listTop)).toInt())

    protected override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        listBottom = h - Ui.dp(context, 30f)
        if (scrubState.active) cancelScrubForLifecycle()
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

        val count = tocCountLabel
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

        val m = metrics()
        c.save()
        c.clipRect(0f, listTop, w, listBottom)
        var y = listTop - scroll
        var row = 0
        while (row < entries.size) {
            if (y + rowH >= listTop - rowH && y <= listBottom + rowH) {
                val entry = entries[row]
                val selected = row == highlight
                val bounds = ChapterScrubGeometry.cardBounds(m, row)
                card.color = when {
                    selected -> t[Ui.C_PRIMARY_CONTAINER]
                    entry.isVolume -> t[Ui.C_SECONDARY_CONTAINER]
                    else -> Ui.cardHighColor(context, t)
                }
                cardRect.set(bounds.left, bounds.top, bounds.right, bounds.bottom)
                UiCard.draw(context, c, cardRect, card, t[Ui.C_OUTLINE], d)
                if (row == pressedRow) {
                    pressPaint.color = Ui.withAlpha(t[Ui.C_PRIMARY], 28)
                    UiCard.fill(c, cardRect, pressPaint, d)
                }
                c.save()
                Ui.clipSurface(context, c, cardRect, first = true, last = true)
                val text = if (entry.isVolume) volumeText else item
                text.color = when {
                    selected -> t[Ui.C_ON_PRIMARY_CONTAINER]
                    entry.isVolume -> t[Ui.C_ON_SECONDARY_CONTAINER]
                    else -> t[Ui.C_ON_SURFACE]
                }
                val textLeft = bounds.left + 12 * d
                val textRight = bounds.right - (if (entry.isVolume) 34 * d else 12 * d)
                val centerY = (bounds.top + bounds.bottom) / 2f
                val label = Ui.ellipsis(text, entry.title, (textRight - textLeft).coerceAtLeast(1f))
                c.drawText(
                    label, textLeft,
                    Ui.baseline(text.ascent(), text.descent(), centerY), text,
                )
                if (entry.isVolume) {
                    val direction = if (entry.volumeId in collapsedVolumes) {
                        Ui.CHEVRON_RIGHT
                    } else {
                        Ui.CHEVRON_DOWN
                    }
                    Ui.drawChevron(
                        c, bounds.right - 17 * d, centerY, direction, text.color,
                        3.5f * d, 1.4f * d,
                    )
                }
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
        if (entries.size > 1 && ChapterScrubGeometry.valid(m)) {
            val needFrame = scrubOverlay.draw(c, m, scrubLabel(), scrubPercent())
            if (scrubState.phase == ChapterScrubPhase.CLOSING && scrubOverlay.closeFinished()) {
                scrubState.finishClose()
                invalidate()
            }
            if (needFrame) {
                if (scrubState.phase == ChapterScrubPhase.LIST) {
                    scheduleGuideTick()
                } else {
                    postInvalidateOnAnimation()
                }
            }
        }
    }

    private fun scrubLabel(): String {
        if (entries.isEmpty()) return ""
        val index = scrubState.previewIndex.coerceIn(0, entries.lastIndex)
        if (index != labelIndex) {
            labelIndex = index
            val entry = entries[index]
            val title = entry.title.trim()
            val fallback = book?.chapterTitle(entry.chapter).orEmpty().trim()
            labelText = when {
                title.isNotEmpty() -> title
                fallback.isNotEmpty() -> fallback
                else -> "第 ${entry.chapter + 1} 章"
            }
        }
        return labelText
    }

    private fun scrubPercent(): Int {
        if (entries.isEmpty()) return 0
        val index = scrubState.previewIndex.coerceIn(0, entries.lastIndex)
        if (index != percentIndex) {
            percentIndex = index
            percentValue = book?.percent(entries[index].chapter, 0, 0)?.coerceIn(0, 100) ?: 0
        }
        return percentValue
    }

    override fun allowsEdgeBackStart(x: Float, y: Float): Boolean {
        if (entries.size <= 1) return true
        if (scrubState.active) return false
        val m = metrics()
        return !ChapterScrubGeometry.isTrackStart(m, x, y)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            return handleDown(e)
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (candidate != null || idleTrack != null || idleTapPointer >= 0 || scrubState.active) {
                cancelScrubForLifecycle()
            }
            return true
        }
        return when (action) {
            MotionEvent.ACTION_MOVE -> handleMove(e)
            MotionEvent.ACTION_UP -> handleUp(e)
            MotionEvent.ACTION_CANCEL -> {
                cancelCandidate()
                idleTrack = null
                idleTapPointer = -1
                if (scrubState.active) {
                    if (scrubState.phase == ChapterScrubPhase.SCRUBBING ||
                        scrubState.phase == ChapterScrubPhase.ARMED_CENTER ||
                        scrubState.phase == ChapterScrubPhase.IDLE ||
                        scrubState.phase == ChapterScrubPhase.COMMITTING
                    ) {
                        supersedePicks()
                        scrubState.cancel()
                    }
                    invalidate()
                }
                pressedRow = -1
                dragged = false
                true
            }
            else -> true
        }
    }

    private fun handleDown(e: MotionEvent): Boolean {
        val m = metrics()
        if (scrubState.phase != ChapterScrubPhase.LIST) {
            when (scrubState.phase) {
                ChapterScrubPhase.IDLE -> {
                    val pointer = e.getPointerId(0)
                    cancelCandidate()
                    idleTrack = null
                    if (centerHit(e.x, e.y)) {
                        idleTapPointer = pointer
                        idleTapX = e.x
                        idleTapY = e.y
                        idleTapDownTime = SystemClock.uptimeMillis()
                    } else {
                        scrubState.clearCenterTap()
                        val side = ChapterScrubGeometry.sideAt(m, e.x, e.y)
                        idleTrack = null
                        if (side != ChapterScrubGeometry.SIDE_NONE) {
                            val press = Press(pointer, side, e.x, e.y)
                            idleTrack = press
                            candidate = press
                            candidateX = e.x
                            candidateY = e.y
                            handler.removeCallbacks(longPress)
                            handler.postDelayed(longPress, LONG_PRESS_MS)
                        }
                    }
                }
                else -> Unit
            }
            return true
        }
        downY = e.y
        dragged = false
        val side = if (entries.size > 1) ChapterScrubGeometry.sideAt(m, e.x, e.y) else ChapterScrubGeometry.SIDE_NONE
        if (side != ChapterScrubGeometry.SIDE_NONE) {
            candidate = Press(e.getPointerId(0), side, e.x, e.y)
            candidateX = e.x
            candidateY = e.y
            downRow = -1
            pressedRow = -1
            handler.removeCallbacks(longPress)
            handler.postDelayed(longPress, LONG_PRESS_MS)
        } else {
            candidate = null
            downRow = ChapterScrubGeometry.cardAt(m, e.x, e.y) ?: -1
            pressedRow = downRow
        }
        invalidate()
        return true
    }

    private fun handleMove(e: MotionEvent): Boolean {
        val m = metrics()
        if (scrubState.phase != ChapterScrubPhase.LIST) {
            if (scrubState.phase == ChapterScrubPhase.IDLE) {
                idleTrack?.let { press ->
                    if (dist(e.x - press.downX, e.y - press.downY) > Ui.dp(context, 8f)) {
                        idleTrack = null
                        idleTapPointer = -1
                        beginScrubAt(e.x, e.y, press.side, m)
                    }
                }
                candidate?.let { press ->
                    if (dist(e.x - press.downX, e.y - press.downY) > Ui.dp(context, 8f)) {
                        cancelCandidate()
                    } else {
                        candidateX = e.x
                        candidateY = e.y
                    }
                }
                if (idleTapPointer >= 0 &&
                    dist(e.x - idleTapX, e.y - idleTapY) > Ui.dp(context, scrubState.config.tapSlopDp)
                ) {
                    idleTapPointer = -1
                }
            }
            if (scrubState.phase == ChapterScrubPhase.SCRUBBING ||
                scrubState.phase == ChapterScrubPhase.ARMED_CENTER
            ) {
                moveScrub(e.x, e.y, m)
            }
            return true
        }

        val press = candidate
        if (press != null) {
            val moved = dist(e.x - press.downX, e.y - press.downY)
            if (moved > Ui.dp(context, 8f)) {
                cancelCandidate()
                dragged = true
                downRow = -1
                pressedRow = -1
            } else {
                candidateX = e.x
                candidateY = e.y
                return true
            }
        }
        val dy = e.y - downY
        if (abs(dy) > Ui.dp(context, 8f)) {
            dragged = true
            pressedRow = -1
        }
        if (dragged) {
            scroll = Math.max(
                0f,
                Math.min(maxScroll().toFloat(), scroll - dy * host.settings.current.touchGain),
            ).toInt()
            downY = e.y
            invalidate()
        }
        return true
    }

    private fun handleUp(e: MotionEvent): Boolean {
        val m = metrics()
        if (scrubState.phase != ChapterScrubPhase.LIST) {
            if (scrubState.phase == ChapterScrubPhase.IDLE) {
                val tapSlop = Ui.dp(context, scrubState.config.tapSlopDp)
                if (idleTapPointer == e.getPointerId(0) && centerHit(e.x, e.y) &&
                    dist(e.x - idleTapX, e.y - idleTapY) <= tapSlop
                ) {
                    val committed = scrubState.centerTap(
                        SystemClock.uptimeMillis(), e.x, e.y, tapSlop, idleTapDownTime,
                    )
                    if (committed) {
                        Haptics.success(context)
                        confirmPreview()
                    }
                }
                cancelCandidate()
                idleTapPointer = -1
                idleTrack = null
                invalidate()
                return true
            }
            if (scrubState.phase == ChapterScrubPhase.SCRUBBING ||
                scrubState.phase == ChapterScrubPhase.ARMED_CENTER
            ) {
                val committed = scrubState.release()
                if (committed) {
                    Haptics.success(context)
                    confirmPreview()
                } else {
                    Haptics.tick(context)
                }
                invalidate()
                return true
            }
            return true
        }

        val press = candidate
        if (press != null) {
            cancelCandidate()
            pressedRow = -1
            downRow = -1
            invalidate()
            return true
        }
        if (!dragged && downRow >= 0) {
            val row = ChapterScrubGeometry.cardAt(m, e.x, e.y)
            if (row == downRow) activateRow(row, e.x)
        }
        pressedRow = -1
        downRow = -1
        dragged = false
        invalidate()
        return true
    }

    private fun triggerLongPress() {
        val press = candidate ?: return
        if (!isAttachedToWindow || !host.isCurrent(this)) return
        if (scrubState.phase != ChapterScrubPhase.LIST &&
            scrubState.phase != ChapterScrubPhase.IDLE
        ) return
        val m = metrics()
        if (ChapterScrubGeometry.sideAt(m, candidateX, candidateY) != press.side) {
            cancelCandidate()
            return
        }
        val angle = ChapterScrubGeometry.sideAngle(m, candidateX, candidateY)
        if (scrubState.beginScrub(angle, press.side, SystemClock.uptimeMillis())) {
            supersedePicks()
            crownScroll.reset()
            candidate = null
            idleTrack = null
            idleTapPointer = -1
            downRow = -1
            pressedRow = -1
            dragged = false
            handler.removeCallbacks(longPress)
            requestDisallowInterceptTouchEvent(true)
            Haptics.click(context)
            invalidate()
        }
    }

    private fun beginScrubAt(x: Float, y: Float, side: Int, m: ChapterScrubGeometry.Metrics): Boolean {
        if (!isAttachedToWindow || !host.isCurrent(this)) return false
        val angle = ChapterScrubGeometry.sideAngle(m, x, y)
        if (!scrubState.beginScrub(angle, side, SystemClock.uptimeMillis())) return false
        supersedePicks()
        crownScroll.reset()
        cancelCandidate()
        idleTrack = null
        idleTapPointer = -1
        requestDisallowInterceptTouchEvent(true)
        Haptics.click(context)
        invalidate()
        return true
    }

    private fun moveScrub(x: Float, y: Float, m: ChapterScrubGeometry.Metrics) {
        val angle = ChapterScrubGeometry.sideAngle(m, x, y)
        val distance = dist(x - m.width / 2f, y - m.height / 2f)
        val radius = ChapterScrubGeometry.radius(m).coerceAtLeast(1f)
        val outcome = scrubState.move(
            angle, distance / radius, SystemClock.uptimeMillis(),
        )
        if (outcome.enteredCenter) Haptics.click(context)
        if (outcome.previewChanged) Haptics.tick(context)
        if (outcome.previewChanged || outcome.enteredCenter || outcome.leftCenter) invalidate()
    }

    private fun centerHit(x: Float, y: Float): Boolean {
        val m = metrics()
        if (!ChapterScrubGeometry.valid(m)) return false
        val r = ChapterScrubGeometry.radius(m)
        if (r <= 0f) return false
        val distance = dist(x - m.width / 2f, y - m.height / 2f)
        return distance <= r * scrubState.config.armEnterRadius
    }

    private fun confirmPreview() {
        val callback = scrubCb ?: cb
        if (callback == null) {
            scrubState.reset()
            invalidate()
            return
        }
        val row = scrubState.previewIndex
        if (row !in entries.indices) {
            if (scrubState.phase == ChapterScrubPhase.COMMITTING) {
                // 没有可提交项时回到 IDLE 的等价安全态，避免卡在 COMMITTING。
                scrubState.reset()
                invalidate()
            }
            return
        }
        supersedePicks()
        resolveAndDispatch(row, callback)
    }

    private fun cancelCandidate() {
        handler.removeCallbacks(longPress)
        candidate = null
    }

    private fun cancelScrubForLifecycle() {
        cancelCandidate()
        idleTrack = null
        idleTapPointer = -1
        if (scrubState.active) scrubState.reset()
        supersedePicks()
        pressedRow = -1
        downRow = -1
        dragged = false
        invalidate()
    }

    private fun pick(row: Int) {
        resolveAndDispatch(row, cb)
    }

    /** 卷标题行的标题区域跳到卷首，右侧 chevron 只负责折叠/展开。 */
    private fun activateRow(row: Int, x: Float) {
        val entry = entries.getOrNull(row) ?: return
        if (entry.isVolume && isVolumeToggleHit(row, x)) {
            toggleVolume(entry.volumeId)
        } else {
            pick(row)
        }
    }

    private fun isVolumeToggleHit(row: Int, x: Float): Boolean {
        val entry = entries.getOrNull(row) ?: return false
        if (!entry.isVolume) return false
        val bounds = ChapterScrubGeometry.cardBounds(metrics(), row)
        return x >= bounds.right - 34 * Ui.unit(context)
    }

    private fun toggleVolume(volumeId: Int) {
        if (volumeId < 0) return
        cancelCandidate()
        if (!collapsedVolumes.remove(volumeId)) collapsedVolumes.add(volumeId)
        entries = TocItems.visible(allEntries, collapsedVolumes)
        highlight = TocItems.highlightIndex(entries, allEntries, current)
        scrubState = ChapterScrubState(entries.size, highlight)
        scrubOverlay = ChapterScrubOverlay(context, scrubState)
        labelIndex = -1
        percentIndex = -1
        metricsCache = null
        scroll = scroll.coerceIn(0, maxScroll())
        Haptics.click(context)
        invalidate()
    }

    /**
     * 共用目录项解析：普通点按与快滑确认只在回调来源上区分，
     * fragment 的 IO 解析、错误回退与 token 校验完全复用。
     */
    private fun resolveAndDispatch(row: Int, callback: Callback?) {
        val entry = entries[row]
        if (entry.fragment.isNullOrEmpty()) {
            callback?.onPick(entry.chapter, entry.offset)
            return
        }
        val epub = book as? EpubBook ?: run {
            callback?.onPick(entry.chapter, 0)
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
                if (token == pickToken && host.isCurrent(this@TocView)) {
                    callback?.onPick(entry.chapter, offset)
                }
            }
        }
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll.toFloat()
    override fun listFlingMaxScroll() = maxScroll()
    override fun setListFlingScroll(value: Int) {
        scroll = value.coerceIn(0, maxScroll())
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        if (candidate != null) return true
        if (scrubState.phase == ChapterScrubPhase.LIST) {
            val step = Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(delta), e.eventTime))
            scroll = Math.max(0f, Math.min(maxScroll().toFloat(), scroll - step)).toInt()
            invalidate()
            return true
        }
        if (scrubState.phase == ChapterScrubPhase.ARMED_CENTER) return true
        if (scrubState.phase == ChapterScrubPhase.SCRUBBING ||
            scrubState.phase == ChapterScrubPhase.IDLE
        ) {
            if (scrubState.onCrown(delta, e.eventTime) >= 0) Haptics.tick(context)
            invalidate()
        }
        return true
    }

    override fun handleKey(code: Int): Boolean {
        if (scrubState.phase != ChapterScrubPhase.LIST) {
            // 只吞掉列表导航键；返回键必须继续走 onBack，否则无法收起覆盖层。
            return code == KeyEvent.KEYCODE_NAVIGATE_NEXT ||
                code == KeyEvent.KEYCODE_DPAD_DOWN ||
                code == KeyEvent.KEYCODE_NAVIGATE_PREVIOUS ||
                code == KeyEvent.KEYCODE_DPAD_UP
        }
        scroll = when (code) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT, KeyEvent.KEYCODE_DPAD_DOWN -> Math.min(maxScroll(), scroll + rowH.toInt())
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS, KeyEvent.KEYCODE_DPAD_UP -> Math.max(0, scroll - rowH.toInt())
            else -> return false
        }
        invalidate()
        return true
    }

    override fun onBack(): Boolean {
        if (scrubState.active) {
            if (scrubState.phase == ChapterScrubPhase.SCRUBBING ||
                scrubState.phase == ChapterScrubPhase.ARMED_CENTER ||
                scrubState.phase == ChapterScrubPhase.IDLE ||
                scrubState.phase == ChapterScrubPhase.COMMITTING
            ) {
                cancelCandidate()
                idleTrack = null
                idleTapPointer = -1
                supersedePicks()
                scrubState.cancel()
                invalidate()
            }
            return true
        }
        host.setScreen(back)
        return true
    }

    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (!has) cancelScrubForLifecycle()
    }

    override fun onPause() {
        cancelScrubForLifecycle()
        super.onPause()
    }

    protected override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        guideTickScheduled = false
        candidate = null
        idleTrack = null
        idleTapPointer = -1
        supersedePicks()
        scrubState.reset()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val LONG_PRESS_MS = 360L
        const val GUIDE_FRAME_MS = 66L
    }
}
