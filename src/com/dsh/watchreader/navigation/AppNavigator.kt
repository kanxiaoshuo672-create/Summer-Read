package com.dsh.watchreader.navigation

import android.widget.Toast
import com.dsh.watchreader.ui.AllBookmarksView
import com.dsh.watchreader.ui.BackupView
import com.dsh.watchreader.Book
import com.dsh.watchreader.ui.BookMenuView
import com.dsh.watchreader.ui.BookmarkView
import com.dsh.watchreader.ui.CollectionPickerView
import com.dsh.watchreader.imports.ImportView
import com.dsh.watchreader.ui.LibraryView
import com.dsh.watchreader.MainActivity
import com.dsh.watchreader.ui.OnboardingView
import com.dsh.watchreader.ui.reader.ReaderMenuView
import com.dsh.watchreader.ui.reader.ReaderView
import com.dsh.watchreader.ui.ReadingRecordView
import com.dsh.watchreader.ui.ReadingStatsView
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ui.SettingsView
import com.dsh.watchreader.ui.reader.TocView
import com.dsh.watchreader.imports.TransferHubView
import com.dsh.watchreader.Ui
import com.dsh.watchreader.bt.BtTransferView
import com.dsh.watchreader.imports.UploadView
import com.dsh.watchreader.viewmodel.ImportViewModel
import com.dsh.watchreader.viewmodel.ReaderHostViewModel
import com.dsh.watchreader.viewmodel.ReaderHostViewModel.OpenState

/**
 * 页面导航与阅读器宿主协调。
 *
 * Activity 只保留生命周期、输入分发和系统服务；这里负责“下一步显示哪个 Screen”、
 * 打开/关闭阅读器以及 Activity 重建后的页面恢复。
 */
internal class AppNavigator(
    private val activity: MainActivity,
    private val hostModel: ReaderHostViewModel,
    private val importModel: ImportViewModel,
    private val stateManager: ScreenStateManager,
) {
    private var readerView: ReaderView? = null
    /** 非书架入口的返回动作；为空表示从书架进入阅读。 */
    private var readerExit: (() -> Unit)? = null

    fun setScreen(next: Screen) {
        val old = activity.screen
        if (old === next) return
        activity.dismissBookSearch()
        if (old is ImportView) importModel.reset()
        if (old is MainActivity.LoadingView && next !is ReaderView && next !is MainActivity.LoadingView && readerView == null) {
            hostModel.closeBook()
        }
        if (old is UploadView && next !is UploadView) activity.stopServer()
        activity.screen = next
        val container = checkNotNull(activity.root)
        if (old != null) {
            old.visibility = android.view.View.GONE
            container.removeView(old)
            old.clearModels()
        }
        container.addView(next, android.widget.FrameLayout.LayoutParams(-1, -1))
        next.visibility = android.view.View.VISIBLE
        next.setBackgroundColor(Ui.palette(activity)[0])
        next.requestLayout()
        container.requestLayout()
        container.invalidate()
        next.onShown()
        next.requestFocus()
        activity.applyPageKeepScreen()
    }

    fun showLibrary() {
        readerExit = null
        setScreen(LibraryView(activity))
        closeReading()
    }

    val readingFromLibrary: Boolean get() = readerExit == null

    /** 阅读页退出：书架入口回书架，其他入口回到打开阅读的上级页面。 */
    fun leaveReading() {
        val exit = readerExit
        readerExit = null
        if (exit == null) {
            showLibrary()
            return
        }
        closeReading()
        exit.invoke()
    }

    fun closeReading() {
        releaseViews()
        hostModel.closeBook()
    }

    /** Activity 销毁时只释放视图，不销毁由 ViewModel 持有的打开书籍（旋转屏）。 */
    fun releaseViews() {
        readerView?.clearModels()
        readerView = null
        stateManager.clearPendingPage()
    }

    fun openBook(name: String) = openBookAt(name, -1, 0)

    fun openBookAt(name: String, chapter: Int, offset: Int) = openBookAt(name, chapter, offset, auto = false)

    fun openBookAt(name: String, chapter: Int, offset: Int, auto: Boolean) =
        openReading(name, chapter, offset, auto, preview = false, onExit = null)

    fun openBookFrom(name: String, chapter: Int, offset: Int, onExit: () -> Unit) =
        openReading(name, chapter, offset, auto = false, preview = false, onExit = onExit)

    fun openBookmarkPreview(name: String, chapter: Int, offset: Int, onExit: () -> Unit) =
        openReading(name, chapter, offset, auto = false, preview = true, onExit = onExit)

    private fun openReading(
        name: String,
        chapter: Int,
        offset: Int,
        auto: Boolean,
        preview: Boolean,
        onExit: (() -> Unit)?,
    ) {
        readerExit = onExit
        if (activity.screen !is MainActivity.LoadingView) setScreen(MainActivity.LoadingView(activity))
        closeReading()
        hostModel.openBook(name, chapter, offset, auto, preview)
    }

    fun restoreOrResume(snapshot: ScreenSnapshot?): Boolean {
        if (snapshot != null && restoreScreen(snapshot)) return true
        val resume = hostModel.resumeBook()
        if (resume != null) openBook(resume) else showLibrary()
        return false
    }

    fun handleBack(): Boolean {
        if (activity.screen?.onBack() == true) return true
        if (activity.screen !is LibraryView) {
            showLibrary()
            return true
        }
        return false
    }

    fun showOpenState(state: OpenState) {
        if (activity.isFinishing || activity.isDestroyed || hostModel.openState.value !== state) return
        when (state) {
            OpenState.Idle -> Unit
            is OpenState.Loading -> if (activity.screen !is MainActivity.LoadingView) {
                setScreen(MainActivity.LoadingView(activity))
            }
            is OpenState.Ready -> {
                if (readerView != null) return
                // 下一卷是独立状态流：ReaderView 附着期间更新按钮，不重建阅读器。
                val reader = ReaderView(
                    activity, state.book, state.reader, hostModel.nextState, state.request.auto,
                    state.request.preview,
                )
                readerView = reader
                val saved = stateManager.pendingSnapshot()
                stateManager.clearPendingPage()
                setScreen(saved?.let { restorePage(it, reader, state.book) } ?: reader)
            }
            is OpenState.Failed -> {
                Toast.makeText(activity, state.message, Toast.LENGTH_LONG).show()
                showLibrary()
            }
        }
    }

    /** 当前页面的最小可恢复状态。 */
    fun currentSnapshot(): ScreenSnapshot? {
        val page = activity.screen
        val fromReader = readerView != null
        var snapshot: ScreenSnapshot? = when (page) {
            is LibraryView -> ScreenSnapshot("library")
            is MainActivity.LoadingView -> null
            is ReaderView -> ScreenSnapshot("reader")
            is ReaderMenuView -> ScreenSnapshot("readerMenu", auto = page.autoOnReturn)
            is TocView -> ScreenSnapshot("toc")
            is BookmarkView -> ScreenSnapshot("bookmarks")
            is AllBookmarksView -> ScreenSnapshot("allBookmarks")
            is BookMenuView -> ScreenSnapshot("bookMenu", book = page.name)
            is CollectionPickerView -> ScreenSnapshot("collectionPicker", book = page.name)
            is ReadingStatsView -> ScreenSnapshot("stats")
            is ReadingRecordView -> ScreenSnapshot(
                "record", title = page.recordTitle, books = page.recordBooks,
            )
            is SettingsView -> ScreenSnapshot("settings", settingsScroll = page.scrollRatio())
            is BackupView -> ScreenSnapshot("backup")
            is TransferHubView -> ScreenSnapshot("transfer")
            is BtTransferView -> ScreenSnapshot("bt")
            is ImportView -> ScreenSnapshot("import")
            is UploadView -> ScreenSnapshot("upload")
            is OnboardingView -> when {
                // 设置页重新查看时只恢复设置页，不把“重新查看”当成首次启动状态。
                page.revisit -> ScreenSnapshot("settings")
                hostModel.onboardingDone() -> ScreenSnapshot("guide")
                else -> null
            }
            else -> null
        }
        if (snapshot == null && (page is MainActivity.LoadingView || page == null)) {
            val request = when (val state = hostModel.openState.value) {
                is OpenState.Loading -> state.request
                is OpenState.Ready -> state.request
                else -> null
            }
            if (request != null) {
                snapshot = ScreenSnapshot(
                    "loading",
                    book = request.name,
                    chapter = request.chapter,
                    offset = request.offset,
                )
            }
        }
        return snapshot?.copy(fromReader = fromReader)
    }

    private fun restoreScreen(snapshot: ScreenSnapshot): Boolean {
        when {
            snapshot.route == "loading" -> {
                if (hostModel.openState.value is OpenState.Idle) {
                    val name = snapshot.book ?: return false
                    openBookAt(name, snapshot.chapter, snapshot.offset)
                }
                return true
            }
            snapshot.fromReader -> {
                if (hostModel.openState.value is OpenState.Idle) {
                    val name = hostModel.resumeBook() ?: return false
                    openBook(name)
                    // openBook -> closeReading 会清空 pending，必须在打开之后再挂起。
                    stateManager.holdPendingPage(snapshot)
                } else {
                    stateManager.holdPendingPage(snapshot)
                }
                return true
            }
            else -> {
                val restored = restorePage(snapshot, null, null) ?: return false
                setScreen(restored)
                return true
            }
        }
    }

    fun restorePage(snapshot: ScreenSnapshot, reader: ReaderView?, book: Book? = null): Screen? {
        val back = Runnable { if (reader != null) setScreen(reader) else showLibrary() }
        fun settingsPage() = SettingsView(activity, back, snapshot.settingsScroll)
        return when (snapshot.route) {
            "library" -> LibraryView(activity)
            "reader" -> reader
            "readerMenu" -> ReaderMenuView(activity, checkNotNull(reader), checkNotNull(book), snapshot.auto)
            "toc" -> {
                checkNotNull(reader)
                TocView(
                    activity, book, reader.chapterIndex(),
                    TocView.Callback { chapter, offset ->
                        reader.openChapter(chapter, offset)
                        setScreen(reader)
                    },
                    reader,
                    TocView.Callback { chapter, offset ->
                        reader.openChapterWithOrigin(chapter, offset)
                        setScreen(reader)
                    },
                )
            }
            "bookmarks" -> BookmarkView(activity, checkNotNull(reader), checkNotNull(book), back)
            "allBookmarks" -> AllBookmarksView(activity)
            "bookMenu" -> snapshot.book?.let { name -> BookMenuView(activity, name) }
            "collectionPicker" -> snapshot.book?.let { name -> CollectionPickerView(activity, name) }
            "stats" -> ReadingStatsView(activity)
            "record" -> if (snapshot.books.isEmpty()) null else ReadingRecordView(
                activity, snapshot.title ?: "阅读记录", snapshot.books,
            )
            "settings" -> settingsPage()
            "backup" -> BackupView(activity, Runnable { setScreen(settingsPage()) })
            "guide" -> OnboardingView(activity, Runnable { setScreen(settingsPage()) }, revisit = true)
            "transfer" -> TransferHubView(activity)
            "bt" -> BtTransferView(activity)
            "import" -> ImportView(activity, TransferHubView(activity))
            "upload" -> UploadView(activity, TransferHubView(activity))
            else -> null
        }
    }

}
