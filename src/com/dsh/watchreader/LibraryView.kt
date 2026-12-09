package com.dsh.watchreader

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
import com.google.android.material.button.MaterialButton
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.ui.library.ShelfMetrics
import com.dsh.watchreader.viewmodel.LibraryViewModel
import kotlin.math.roundToInt

/** 书架：ViewModel 绑定、页面导航和触摸入口；绘制/几何分别由 Renderer/Geometry 负责。 */
open class LibraryView(a: MainActivity) : Screen(a) {
    private val model = screenModel { LibraryViewModel(a.repository.catalog, a.repository.shelf, a.repository.stats) }
    private val all get() = model.state.value.all
    private val books get() = model.state.value.books
    private val wordCounts get() = model.state.value.wordCounts
    private val searchQuery get() = model.state.value.query
    private val renderer = LibraryRenderer(a)
    private val handler = Handler(Looper.getMainLooper())
    private val rowH get() = renderer.rowHeight
    private val listTop get() = renderer.listTop
    private var listBottom = 0f
    private var scroll = 0
    private var emptyButton: MaterialButton? = null
    private val emptyRect = RectF()

    private var shelfDialog: Dialog? = null
    private var deleteArmed: String? = null
    private var laidOutBooks: List<String>? = null
    private var laidOutQuery: String? = null
    private val clearDelete = Runnable {
        deleteArmed = null
        invalidate()
    }

    private val touch = LibraryTouchController(
        object : LibraryTouchController.Host {
            override fun unit() = Ui.unit(act)
            override fun listTop() = this@LibraryView.listTop
            override fun listBottom() = this@LibraryView.listBottom
            override fun rowHeight() = this@LibraryView.rowH
            override fun scroll() = this@LibraryView.scroll
            override fun setScroll(value: Int) { this@LibraryView.scroll = value }
            override fun maxScroll() = this@LibraryView.maxScroll()
            override fun touchGain() = act.settings.current.touchGain
            override fun indexAt(y: Float) = this@LibraryView.indexAt(y)
            override fun actionBounds(index: Int) = renderer.actionBounds(
                index, this@LibraryView.scroll, this@LibraryView.listBottom,
                this@LibraryView.width, this@LibraryView.height,
            )
            override fun tabScroll() = renderer.tabScroll
            override fun setTabScroll(value: Float) = renderer.setTabScroll(value)
            override fun tabIndexAt(x: Float, y: Float) = renderer.tabIndexAt(x, y)
            override fun tabLeft() = renderer.tabLeft
            override fun tabRight() = renderer.tabRight
            override fun emptyButtonVisible() = emptyButton?.visibility == View.VISIBLE
            override fun emptyRectContains(x: Float, y: Float) = emptyRect.contains(x, y)
            override fun onLongPress(index: Int) {
                if (index !in books.indices) return
                deleteArmed = null
                handler.removeCallbacks(clearDelete)
                val details = books[index]
                saveScrollAnchor()
                Haptics.tick(act)
                act.setScreen(BookMenuView(act, details.name))
            }
            override fun onOpenBook(index: Int) {
                if (index in books.indices) act.openBook(books[index].name)
            }
            override fun onTogglePin(index: Int) {
                if (index !in books.indices) return
                deleteArmed = null
                model.togglePin(books[index])
                invalidate()
            }
            override fun onDelete(index: Int) {
                if (index in books.indices) askDelete(books[index].name)
            }
            override fun onTab(index: Int) = handleTab(index)
            override fun onPressCancelled() {
                deleteArmed = null
                handler.removeCallbacks(clearDelete)
                invalidate()
            }
            override fun saveScrollAnchor() = this@LibraryView.saveScrollAnchor()
            override fun invalidate() = this@LibraryView.invalidate()
        },
        LibraryTouchController.HandlerScheduler(handler),
    )

    private fun renderShelf(state: LibraryViewModel.State) {
        // 字数在后台陆续补齐时会反复刷新，此时不能重置滚动位置。
        val names = state.books.map { it.name }
        if (names != laidOutBooks || state.query != laidOutQuery) {
            val anchor = state.books.indexOfFirst { it.name == act.libraryAnchor }
            scroll = when {
                state.query.isNotEmpty() || state.books.isEmpty() -> 0
                anchor >= 0 -> ((anchor + act.libraryAnchorFraction) * rowH).roundToInt()
                else -> act.libraryScroll
            }
            laidOutBooks = names
            laidOutQuery = state.query
        }
        clampScroll()
        updateEmptyButton()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        model.refresh()
        renderState(model.state, ::renderShelf)
    }

    protected override fun onSizeChanged(w: Int, h: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(w, h, oldWidth, oldHeight)
        listBottom = h - Ui.dp(act, 16f)
        clampScroll()
    }

    private fun updateEmptyButton() {
        if (books.isNotEmpty()) {
            emptyButton?.visibility = View.GONE
            return
        }
        val label = emptyActionLabel()
        val button = emptyButton ?: M3eControls.button(act, label, View.OnClickListener {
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
        val bounds = LibraryGeometry.emptyButton(width, listTop, listBottom, Ui.unit(act))
        emptyRect.set(bounds.left, bounds.top, bounds.right, bounds.bottom)
        val button = emptyButton ?: return
        if (button.visibility != View.VISIBLE) return
        val x0 = emptyRect.left.roundToInt()
        val y0 = emptyRect.top.roundToInt()
        val x1 = emptyRect.right.roundToInt()
        val y1 = emptyRect.bottom.roundToInt()
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(Ui.sp(act, 12f), emptyRect.height() * .48f))
        button.measure(
            MeasureSpec.makeMeasureSpec(x1 - x0, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(y1 - y0, MeasureSpec.EXACTLY),
        )
        button.layout(x0, y0, x1, y1)
    }

    private fun emptyActionLabel(): String = if (searchQuery.isEmpty()) "导入书籍" else "清除搜索"

    private fun activateEmptyAction() {
        if (searchQuery.isNotEmpty()) applySearch("")
        else act.setScreen(TransferHubView(act))
    }

    protected override fun onDraw(c: Canvas) {
        renderer.draw(c, LibraryRenderer.RenderState(
            books = books,
            allCount = all.size,
            query = searchQuery,
            totalSeconds = model.state.value.totalSeconds,
            wordCounts = wordCounts,
            scroll = scroll,
            deleteArmed = deleteArmed,
            listBottom = listBottom,
            width = width,
            height = height,
        ))
    }

    private fun indexAt(y: Float): Int =
        ShelfMetrics.indexAt(y, listTop, listBottom, rowH, scroll, books.size)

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
            2 -> act.setScreen(AllBookmarksView(act))
            3 -> act.setScreen(ReadingStatsView(act))
            4 -> act.setScreen(SettingsView(act, Runnable { act.showLibrary() }))
            5 -> act.setScreen(TransferHubView(act))
            else -> applySearch("")
        }
    }

    private fun applySearch(query: String) {
        cancelShelfPress()
        handler.removeCallbacks(clearDelete)
        scroll = 0
        saveScrollAnchor()
        model.applyQuery(query)
        renderShelf(model.state.value)
    }

    private fun showSearchDialog() {
        cancelShelfPress()
        shelfDialog = LibrarySearchDialog.show(act, all, searchQuery, object : LibrarySearchDialog.Callback {
            override fun onApply(query: String) = applySearch(query)

            override fun onOpenBook(name: String) = act.openBook(name)
        })
    }

    private fun dismissShelfDialog() {
        shelfDialog?.dismiss()
        shelfDialog = null
    }

    private fun askDelete(name: String) {
        if (name == deleteArmed) {
            deleteArmed = null
            handler.removeCallbacks(clearDelete)
            if (model.delete(name)) Haptics.success(act)
        } else {
            deleteArmed = name
            Haptics.warning(act)
            handler.removeCallbacks(clearDelete)
            handler.postDelayed(clearDelete, Ui.CONFIRM_TIMEOUT_MS)
        }
        invalidate()
    }

    private fun maxScroll(): Int =
        ShelfMetrics.maxScroll(books.size, rowH, listTop, listBottom, height)

    private fun clampScroll() {
        if (height <= 0 || listBottom <= listTop) return
        scroll = ShelfMetrics.clamp(scroll, books.size, rowH, listTop, listBottom, height)
        saveScrollAnchor()
    }

    private fun saveScrollAnchor() {
        act.libraryScroll = scroll
        if (scroll == 0 || books.isEmpty()) {
            act.libraryAnchor = null
            act.libraryAnchorFraction = 0f
            return
        }
        val position = scroll / rowH
        val index = position.toInt().coerceIn(0, books.lastIndex)
        act.libraryAnchor = books[index].name
        act.libraryAnchorFraction = position - index
    }

    private fun cancelShelfPress() {
        touch.cancelPress()
    }

    override fun onPause() {
        dismissShelfDialog()
        cancelShelfPress()
        handler.removeCallbacks(clearDelete)
        super.onPause()
    }

    protected override fun onDetachedFromWindow() {
        dismissShelfDialog()
        cancelShelfPress()
        handler.removeCallbacks(clearDelete)
        super.onDetachedFromWindow()
    }

    override fun handleRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL) return false
        var delta = e.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        val step = Ui.dp(act, act.settings.current.crownScrollDp(delta))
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
