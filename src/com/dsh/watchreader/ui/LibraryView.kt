package com.dsh.watchreader.ui

import kotlin.math.roundToInt
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import android.view.View.MeasureSpec
import com.dsh.watchreader.imports.TransferHubView
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.ui.library.LibraryLayout
import com.dsh.watchreader.ui.library.ShelfLayout
import com.dsh.watchreader.ui.library.ShelfLayoutCache
import com.dsh.watchreader.ui.library.ShelfMetrics
import com.dsh.watchreader.viewmodel.LibraryViewModel
import com.dsh.watchreader.viewmodel.ShelfSortMode
import com.dsh.watchreader.viewmodel.ShelfRow
import com.dsh.watchreader.viewmodel.ShelfRows

/**
 * 书架：ViewModel 绑定、页面导航和触摸入口；绘制/几何分别由 Renderer/Geometry 负责。
 *
 * 多卷同名书和手动合集折成一行（合集头），点行展开分卷、点分卷打开；分卷是紧凑
 * 行，长按进书籍详情，那里仍可删除或重新归入合集。
 */
internal open class LibraryView(host: ScreenHost) : Screen(host) {
    private val model = screenModel {
        LibraryViewModel(
            host.catalog,
            host.shelf,
            host.stats,
            host.collections,
            host.libraryExpanded,
            host.libraryCache,
            sortEnabled = { host.settings.current.recentOnTop },
            sortMode = { ShelfSortMode.fromOrdinal(host.settings.current.shelfSortMode) },
            recentBookProvider = { host.reading.recentBook() },
        )
    }
    private val all get() = model.state.value.all
    private val rows get() = model.state.value.rows
    private val wordCounts get() = model.state.value.wordCounts
    private val searchQuery get() = model.state.value.query
    private val collectionCount get() = model.state.value.collectionCount
    private val loading get() = model.state.value.loading
    private val loadFailed get() = model.state.value.loadFailed
    private val renderer = LibraryRenderer(host.appContext)
    private val handler = Handler(Looper.getMainLooper())
    private val rowH get() = renderer.rowHeight
    private val bookCardH get() = renderer.bookCardHeight
    private val groupH get() = renderer.groupHeight
    private val childH get() = renderer.childHeight
    private val listTop get() = renderer.listTop
    private var listBottom = 0f
    private var scroll = 0
    private var pressedIndex = -1
    private var pressedX = 0f
    private var pressedY = 0f
    private val layoutCache = ShelfLayoutCache()
    private var laidOutOffsets = FloatArray(0)
    private var laidOutGaps = FloatArray(0)
    private var laidOutKeys: List<String>? = null
    private var expandAnimator: ValueAnimator? = null
    private var expandAnimKey: String? = null
    private var expandProgress = 1f
    private var pendingCollapseKey: String? = null
    private var pressScale = 1f
    private var pressAnimator: ValueAnimator? = null
    private var laidOutQuery: String? = null
    private var emptyButton: MaterialButton? = null
    private val emptyRect = RectF()
    private var firstDrawStartedAt = 0L
    private var firstContentDrawMs = 0L

    private var shelfDialog: Dialog? = null

    private val touch = LibraryTouchController(
        object : LibraryTouchController.Host {
            override fun unit() = Ui.unit(context)
            override fun listTop() = this@LibraryView.listTop
            override fun listBottom() = this@LibraryView.listBottom
            override fun rowHeight() = this@LibraryView.rowH
            override fun scroll() = this@LibraryView.scroll
            override fun setScroll(value: Int) { this@LibraryView.scroll = value }
            override fun maxScroll() = this@LibraryView.maxScroll()
            override fun touchGain() = host.settings.current.touchGain
            override fun indexAt(y: Float) = this@LibraryView.indexAt(y)
            override fun actionBounds(index: Int): LibraryLayout.ActionBounds? {
                val row = rows.getOrNull(index) ?: return null
                // 独立书卡已把置顶/删除迁到长按详情；只有合集头保留行内芯片。
                if (!row.fold) return null
                return renderer.actionBounds(
                    index, this@LibraryView.scroll, this@LibraryView.listBottom,
                    this@LibraryView.width, this@LibraryView.height, layoutOf(rows).offsets, row,
                    renderer.gapAt(row, expandAnimKey, expandProgress),
                )
            }
            override fun tabScroll() = renderer.tabScroll
            override fun setTabScroll(value: Float) = renderer.setTabScroll(value)
            override fun tabIndexAt(x: Float, y: Float) = renderer.tabIndexAt(x, y)
            override fun tabLeft() = renderer.tabLeft
            override fun tabRight() = renderer.tabRight
            override fun emptyButtonVisible() = emptyButton?.visibility == View.VISIBLE
            override fun emptyRectContains(x: Float, y: Float) = emptyRect.contains(x, y)
            override fun onPressAt(index: Int, x: Float, y: Float) {
                pressedX = x
                pressedY = y
                if (pressedIndex == index) return
                pressedIndex = index
                animatePress(
                    if (index >= 0) 0.97f else 1f,
                    if (index >= 0) M3eMotion.PRESS_DOWN_MS else M3eMotion.PRESS_UP_MS,
                )
                invalidate()
            }
            override fun onPress(index: Int) {
                if (pressedIndex == index) return
                pressedIndex = index
                if (index < 0) {
                    animatePress(1f, M3eMotion.PRESS_UP_MS)
                }
                invalidate()
            }
            override fun onLongPress(index: Int) {
                val row = rows.getOrNull(index) ?: return
                // 合集行没有自己的详情页，长按进第一卷的书籍详情（可关闭自动合并、
                // 移出合集）；分卷行直接进自己的详情。
                val book = row.book ?: row.group.books.firstOrNull() ?: return
                saveScrollAnchor()
                Haptics.tick(context)
                host.setScreen(BookMenuView(host, book.name))
            }
            override fun onOpenBook(index: Int) {
                val row = rows.getOrNull(index) ?: return
                if (row.fold) {
                    toggleGroup(row)
                } else {
                    row.book?.let { host.openBook(it.name) }
                }
            }
            override fun onTogglePin(index: Int) {
                val row = rows.getOrNull(index) ?: return
                if (row.fold) model.togglePin(row.group) else row.book?.let { model.togglePin(it) }
                invalidate()
            }
            override fun onDelete(index: Int) {
                val row = rows.getOrNull(index) ?: return
                if (row.fold) detachGroup(row)
            }
            override fun onTab(index: Int) = handleTab(index)
            override fun onPressCancelled() {
                pressedIndex = -1
                animatePress(1f, M3eMotion.PRESS_UP_MS)
                invalidate()
            }
            override fun saveScrollAnchor() = this@LibraryView.saveScrollAnchor()
            override fun invalidate() = this@LibraryView.invalidate()
        },
        LibraryTouchController.HandlerScheduler(handler),
    )

    /**
     * 行集合变化时尽量保持「顶部那一行 + 行内偏移」不动：
     * 展开/收起合集、删除书、字数补齐都不会让视口跳走。
     */
    private fun renderShelf(state: LibraryViewModel.State) {
        val currentRows = state.rows
        // 首屏还没读到目录时不要清掉恢复用的滚动锚点，也不能显示“书架为空”。
        if (currentRows.isEmpty() && state.all.isEmpty() && (state.loading || state.loadFailed)) {
            laidOutKeys = emptyList()
            laidOutQuery = state.query
            updateEmptyButton()
            invalidate()
            return
        }
        val buildsBefore = layoutCache.builds
        val layout = layoutOf(currentRows)
        if (layoutCache.builds != buildsBefore) {
            AppLog.d(
                "ShelfPerf",
                "geometry_build_ms=${layoutCache.lastBuildMs} rows=${currentRows.size} " +
                    "builds=${layoutCache.builds}",
            )
        }
        val offsets = layout.offsets
        val keys = layout.keys
        if (currentRows.isEmpty()) {
            scroll = 0
            host.libraryScroll = 0
            host.libraryAnchor = null
            host.libraryAnchorFraction = 0f
        }
        val queryChanged = state.query != laidOutQuery
        val structureChanged = keys !== laidOutKeys && keys != laidOutKeys
        if (structureChanged || queryChanged) {
            val previous = if (!queryChanged) topAnchor() else null
            scroll = when {
                state.query.isNotEmpty() -> 0
                previous != null -> {
                    val index = keys.indexOf(previous.first)
                    if (index >= 0) (offsets[index] + previous.second).roundToInt()
                    else anchorScroll(currentRows, offsets, layout.heights)
                }
                else -> anchorScroll(currentRows, offsets, layout.heights)
            }
            laidOutKeys = keys
            laidOutQuery = state.query
        }
        laidOutOffsets = offsets
        laidOutGaps = layout.gaps
        if (state.expanded != host.libraryExpanded) {
            host.libraryExpanded = LinkedHashSet(state.expanded)
        }
        clampScroll()
        updateEmptyButton()
        invalidate()
    }

    private fun layoutOf(current: List<ShelfRow>): ShelfLayout =
        layoutCache.layout(
            current, bookCardH, childH, groupH, renderer.cardGap, renderer.groupGap,
            expandAnimKey, expandProgress,
        )

    /** 当前视口顶部那一行的 key 与行内偏移；旧行集合为空时返回 null。 */
    private fun topAnchor(): Pair<String, Int>? {
        val keys = laidOutKeys ?: return null
        if (keys.isEmpty() || laidOutOffsets.size < 2) return null
        val index = ShelfMetrics.indexAt(
            listTop, listTop, listBottom, laidOutOffsets, scroll,
            renderer.cardGap, laidOutGaps,
        )
        if (index !in keys.indices) return null
        return keys[index] to (scroll - laidOutOffsets[index]).toInt()
    }

    private fun anchorScroll(currentRows: List<ShelfRow>, offsets: FloatArray, heights: FloatArray): Int {
        val index = ShelfRows.indexOf(currentRows, host.libraryAnchor)
        if (index < 0) return host.libraryScroll
        val fraction = host.libraryAnchorFraction.coerceIn(0f, 1f)
        return (offsets[index] + heights[index] * fraction).roundToInt()
    }

    /** Called when a Bluetooth transfer finishes while the shelf is visible. */
    internal fun refreshShelfNow() = model.refresh(force = true)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (firstDrawStartedAt == 0L) firstDrawStartedAt = System.nanoTime()
        model.refresh()
        renderState(model.state, ::renderShelf)
    }

    /** 从后台恢复时重新校验；刷新在后台完成，缓存书籍保持可见。 */
    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    protected override fun onSizeChanged(w: Int, h: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(w, h, oldWidth, oldHeight)
        listBottom = h - Ui.dp(context, 16f)
        layoutCache.clear()
        clampScroll()
    }

    private fun updateEmptyButton() {
        if (rows.isNotEmpty() || loading) {
            emptyButton?.visibility = View.GONE
            return
        }
        val label = emptyActionLabel()
        val button = emptyButton ?: M3eControls.button(host, label, View.OnClickListener {
            activateEmptyAction()
        }).apply {
            insetTop = 0
            insetBottom = 0
            includeFontPadding = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, 0)
            this@LibraryView.addView(this, FrameLayout.LayoutParams(0, 0))
        }.also { emptyButton = it }
        button.text = label
        button.visibility = View.VISIBLE
    }

    protected override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        emptyRect.setEmpty()
        if (listBottom <= listTop) return
        val bounds = LibraryGeometry.emptyButton(width, listTop, listBottom, Ui.unit(context))
        emptyRect.set(bounds.left, bounds.top, bounds.right, bounds.bottom)
        val button = emptyButton ?: return
        if (button.visibility != View.VISIBLE) return
        val x0 = emptyRect.left.roundToInt()
        val y0 = emptyRect.top.roundToInt()
        val x1 = emptyRect.right.roundToInt()
        val y1 = emptyRect.bottom.roundToInt()
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(Ui.sp(context, 12f), emptyRect.height() * .48f))
        button.measure(
            MeasureSpec.makeMeasureSpec(x1 - x0, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(y1 - y0, MeasureSpec.EXACTLY),
        )
        button.layout(x0, y0, x1, y1)
    }

    private fun emptyActionLabel(): String = when {
        loadFailed -> "重试"
        searchQuery.isEmpty() -> "导入书籍"
        else -> "清除搜索"
    }

    private fun activateEmptyAction() {
        if (loading) return
        if (loadFailed) {
            model.refresh(force = true)
            return
        }
        if (searchQuery.isNotEmpty()) applySearch("")
        else host.setScreen(TransferHubView(host))
    }

    protected override fun onDraw(c: Canvas) {
        val currentRows = rows
        if (currentRows.isNotEmpty() && firstContentDrawMs == 0L) {
            if (firstDrawStartedAt == 0L) firstDrawStartedAt = System.nanoTime()
            firstContentDrawMs = (System.nanoTime() - firstDrawStartedAt) / 1_000_000L
            AppLog.d(
                "ShelfPerf",
                "first_content_ms=$firstContentDrawMs cache_hit=${model.cacheHit} rows=${currentRows.size}",
            )
        }
        renderer.draw(c, LibraryRenderer.RenderState(
            rows = currentRows,
            allCount = all.size,
            collectionCount = collectionCount,
            query = searchQuery,
            totalSeconds = model.state.value.totalSeconds,
            wordCounts = wordCounts,
            scroll = scroll,
            listBottom = listBottom,
            width = width,
            height = height,
            offsets = layoutOf(currentRows).offsets,
            expanded = model.state.value.expanded,
            loading = loading,
            loadFailed = loadFailed,
            pressedIndex = pressedIndex,
            pressedX = pressedX,
            pressedY = pressedY,
            expandKey = expandAnimKey,
            expandProgress = expandProgress,
            pressScale = pressScale,
        ))
    }

    private fun indexAt(y: Float): Int {
        val layout = layoutOf(rows)
        return ShelfMetrics.indexAt(
            y, listTop, listBottom, layout.offsets, scroll, renderer.cardGap, layout.gaps,
        )
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (touch.intercept(e.toLibraryTouch())) return true
        return super.onInterceptTouchEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        touch.touch(e.toLibraryTouch())
        return true
    }

    private fun MotionEvent.toLibraryTouch(): LibraryTouchController.Touch {
        val action = when (actionMasked) {
            MotionEvent.ACTION_DOWN -> LibraryTouchController.Action.DOWN
            MotionEvent.ACTION_MOVE -> LibraryTouchController.Action.MOVE
            MotionEvent.ACTION_UP -> LibraryTouchController.Action.UP
            MotionEvent.ACTION_CANCEL -> LibraryTouchController.Action.CANCEL
            else -> LibraryTouchController.Action.OTHER
        }
        return LibraryTouchController.Touch(action, x, y)
    }

    private fun handleTab(index: Int) {
        when (index) {
            1 -> showSearchDialog()
            2 -> host.setScreen(AllBookmarksView(host))
            3 -> host.setScreen(ReadingStatsView(host))
            4 -> host.setScreen(SettingsView(host, Runnable { host.showLibrary() }))
            5 -> host.setScreen(TransferHubView(host))
            else -> applySearch("")
        }
    }

    private fun applySearch(query: String) {
        cancelShelfPress()
        scroll = 0
        saveScrollAnchor()
        model.applyQuery(query)
        renderShelf(model.state.value)
    }

    private fun showSearchDialog() {
        cancelShelfPress()
        shelfDialog = LibrarySearchDialog.show(host, all, searchQuery, object : LibrarySearchDialog.Callback {
            override fun onApply(query: String) = applySearch(query)

            override fun onOpenBook(name: String) = host.openBook(name)
        })
    }

    private fun dismissShelfDialog() {
        shelfDialog?.dismiss()
        shelfDialog = null
    }

    private fun toggleGroup(row: ShelfRow) {
        // 220ms 展开期间忽略重复点按，避免两段高度动画叠加导致命中错位。
        if (expandAnimator != null) return
        Haptics.click(context)
        val key = row.group.key
        val wasExpanded = key in model.state.value.expanded
        if (!M3eMotion.enabled()) {
            model.toggleGroup(key)
            host.libraryExpanded = model.state.value.expanded.toMutableSet()
            invalidate()
            return
        }
        if (wasExpanded) {
            // 收起先把高度动画跑完，结束再真正移除分卷；期间 rows 仍完整。
            startExpandAnimation(key, 1f, 0f, collapse = true)
        } else {
            // 先挂上 0 高度进度，再提交 rows，避免首帧闪出完整分卷高度。
            expandAnimKey = key
            expandProgress = 0f
            model.toggleGroup(key)
            host.libraryExpanded = model.state.value.expanded.toMutableSet()
            startExpandAnimation(key, 0f, 1f, collapse = false)
        }
    }

    private fun startExpandAnimation(
        key: String,
        from: Float,
        to: Float,
        collapse: Boolean,
    ) {
        expandAnimator?.let { expandAnimator = null; it.cancel() }
        expandAnimKey = key
        expandProgress = from
        pendingCollapseKey = if (collapse) key else null
        if (!M3eMotion.enabled()) {
            finishExpandAnimation()
            return
        }
        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = M3eMotion.EXPAND_MS
            interpolator = M3eMotion.EMPHASIZED_INTERPOLATOR
            addUpdateListener {
                expandProgress = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (expandAnimator !== animation) return
                    expandAnimator = null
                    expandAnimKey = null
                    expandProgress = 1f
                    val collapseKey = pendingCollapseKey
                    pendingCollapseKey = null
                    if (collapseKey != null) {
                        model.toggleGroup(collapseKey)
                        host.libraryExpanded = model.state.value.expanded.toMutableSet()
                    }
                    invalidate()
                }
            })
        }
        expandAnimator = animator
        animator.start()
    }

    /** 系统关闭动画或页面销毁时直接落到终值，不留半展开状态。 */
    private fun finishExpandAnimation() {
        val animator = expandAnimator
        expandAnimator = null
        animator?.cancel()
        val collapseKey = pendingCollapseKey
        pendingCollapseKey = null
        expandAnimKey = null
        expandProgress = 1f
        if (collapseKey != null) {
            model.toggleGroup(collapseKey)
            host.libraryExpanded = model.state.value.expanded.toMutableSet()
        }
        invalidate()
    }

    private fun animatePress(target: Float, duration: Long) {
        val animator = pressAnimator
        pressAnimator = null
        animator?.cancel()
        if (!M3eMotion.enabled()) {
            pressScale = 1f
            invalidate()
            return
        }
        val from = pressScale
        if (from == target) return
        pressAnimator = ValueAnimator.ofFloat(from, target).apply {
            this.duration = duration
            interpolator = M3eMotion.EMPHASIZED_INTERPOLATOR
            addUpdateListener {
                pressScale = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (pressAnimator !== animation) return
                    pressAnimator = null
                }
            })
            start()
        }
    }

    private fun detachGroup(row: ShelfRow) {
        val label = if (row.group.manual) "已移出合集" else "已取消自动合并"
        if (model.detach(row.group)) {
            Haptics.success(context)
            Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
        } else {
            Haptics.warning(context)
            Toast.makeText(context, "保存失败", Toast.LENGTH_SHORT).show()
        }
        host.libraryExpanded = model.state.value.expanded.toMutableSet()
    }

    private fun maxScroll(): Int =
        ShelfMetrics.maxScroll(layoutOf(rows).offsets, listTop, listBottom, height)

    private fun clampScroll() {
        val offsets = layoutOf(rows).offsets
        // 还没量出行时不要落盘锚点，否则首屏会把恢复位置清成 0。
        if (offsets.size < 2 || height <= 0 || listBottom <= listTop) return
        scroll = ShelfMetrics.clamp(scroll, offsets, listTop, listBottom, height)
        saveScrollAnchor()
    }

    private fun saveScrollAnchor() {
        val layout = layoutOf(rows)
        val offsets = layout.offsets
        if (rows.isEmpty() || offsets.size < 2) return
        host.libraryScroll = scroll
        if (scroll <= 0) {
            host.libraryAnchor = null
            host.libraryAnchorFraction = 0f
            return
        }
        val index = ShelfMetrics.indexAt(
            listTop, listTop, listBottom, offsets, scroll, renderer.cardGap, layout.gaps,
        ).takeIf { it in rows.indices } ?: 0
        host.libraryAnchor = rows[index].anchorName
        val height = offsets[index + 1] - offsets[index]
        host.libraryAnchorFraction = if (height > 0f) {
            ((scroll - offsets[index]) / height).coerceIn(0f, 1f)
        } else {
            0f
        }
    }

    private fun cancelShelfPress() {
        touch.cancelPress()
    }

    override fun onPause() {
        dismissShelfDialog()
        cancelShelfPress()
        super.onPause()
    }

    protected override fun onDetachedFromWindow() {
        dismissShelfDialog()
        cancelShelfPress()
        finishExpandAnimation()
        pressAnimator?.let { pressAnimator = null; it.cancel() }
        pressScale = 1f
        super.onDetachedFromWindow()
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll.toFloat()
    override fun listFlingMaxScroll() = maxScroll()
    override fun setListFlingScroll(value: Int) {
        scroll = value.coerceIn(0, maxScroll())
        saveScrollAnchor()
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        val step = Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(delta), e.eventTime))
        scroll = (scroll - step).coerceIn(0f, maxScroll().toFloat()).toInt()
        saveScrollAnchor()
        invalidate()
        return true
    }

    override fun handleKey(code: Int): Boolean {
        scroll = when (code) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT, KeyEvent.KEYCODE_DPAD_DOWN -> minOf(maxScroll(), scroll + rowH.toInt())
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS, KeyEvent.KEYCODE_DPAD_UP -> maxOf(0, scroll - rowH.toInt())
            else -> return false
        }
        saveScrollAnchor()
        invalidate()
        return true
    }
}
