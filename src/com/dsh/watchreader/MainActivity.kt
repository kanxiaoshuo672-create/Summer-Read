package com.dsh.watchreader

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Parcelable
import android.os.SystemClock
import android.text.TextPaint
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.dsh.watchreader.repository.ReaderRepository
import com.dsh.watchreader.repository.SettingsRepository
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.viewmodel.BackupViewModel
import com.dsh.watchreader.viewmodel.LibraryViewModel
import com.dsh.watchreader.viewmodel.BookmarksViewModel
import com.dsh.watchreader.viewmodel.BookBookmarkViewModel
import com.dsh.watchreader.viewmodel.ReadingStatsViewModel
import com.dsh.watchreader.viewmodel.BookDetailsViewModel
import com.dsh.watchreader.viewmodel.BookSearchViewModel
import com.dsh.watchreader.viewmodel.ImportViewModel
import com.dsh.watchreader.viewmodel.ReaderHostViewModel
import com.dsh.watchreader.viewmodel.ReaderHostViewModel.OpenState
import com.dsh.watchreader.viewmodel.model
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.net.Inet4Address

@Suppress("DEPRECATION")
open class MainActivity : ComponentActivity() {
    @JvmField var root: FrameLayout? = null
    @JvmField var screen: Screen? = null
    @JvmField var server: TransferServer? = null
    @get:JvmName("readingSettingsRepository")
    internal val settings by lazy { SettingsRepository.get(this) }
    @get:JvmName("readerRepository")
    internal val repository by lazy { ReaderRepository(applicationContext) }
    private val hostModel by lazy {
        model { ReaderHostViewModel(repository.catalog, repository.reading, repository.bookmarks, settings) }
    }
    internal val importModel by lazy { model { ImportViewModel(repository.imports) } }
    internal val backupModel by lazy { model { BackupViewModel(repository.backup) } }
    internal fun libraryModel() = model { LibraryViewModel(repository.catalog, repository.shelf, repository.stats) }
    internal fun bookmarksModel() = model { BookmarksViewModel(repository.catalog, repository.bookmarks) }
    internal fun bookBookmarksModel(name: String) = model { BookBookmarkViewModel(repository.bookmarks, name) }
    internal fun statsModel() = model { ReadingStatsViewModel(repository.catalog, repository.stats) }
    internal fun bookDetailsModel(name: String) = model { BookDetailsViewModel(repository.catalog, name) }
    internal fun bookSearchModel(name: String) = model { BookSearchViewModel(repository.catalog, name) }
    private val viewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var readerView: ReaderView? = null
    private var restoredScreen: Bundle? = null
    private var bookSearchDialog: Dialog? = null
    private var renderOpening: Job? = null
    @JvmField var libraryScroll: Int = 0
    @JvmField var libraryAnchor: String? = null
    @JvmField var libraryAnchorFraction: Float = 0f

    private var incomingImportConsumed = false
    private var transferWifiLock: WifiManager.WifiLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val container = FrameLayout(this)
        root = container
        setContentView(container)
        applyThemeBackground()
        incomingImportConsumed = savedInstanceState?.getBoolean(STATE_IMPORT_CONSUMED, false) ?: false
        libraryScroll = savedInstanceState?.getInt(STATE_LIBRARY_SCROLL) ?: 0
        libraryAnchor = savedInstanceState?.getString(STATE_LIBRARY_ANCHOR)
        libraryAnchorFraction = savedInstanceState?.getFloat(STATE_LIBRARY_FRACTION) ?: 0f
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (screen?.onBack() == true) return
                if (screen !is LibraryView) showLibrary() else {
                    isEnabled = false
                    try {
                        onBackPressedDispatcher.onBackPressed()
                    } finally {
                        isEnabled = true
                    }
                }
            }
        })
        if (!hostModel.onboardingDone()) {
            setScreen(OnboardingView(this, Runnable {
                hostModel.finishOnboarding()
                resumeReadingOrLibrary()
            }))
        } else if (!consumeIncomingImport() && !restoreScreen(savedInstanceState?.getBundle(STATE_SCREEN))) {
            resumeReadingOrLibrary()
        }
    }

    override fun onStart() {
        super.onStart()
        renderOpening = viewScope.launch { hostModel.openState.collect(::showOpenState) }
    }

    override fun onStop() {
        renderOpening?.cancel()
        renderOpening = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_IMPORT_CONSUMED, incomingImportConsumed)
        outState.putInt(STATE_LIBRARY_SCROLL, libraryScroll)
        outState.putString(STATE_LIBRARY_ANCHOR, libraryAnchor)
        outState.putFloat(STATE_LIBRARY_FRACTION, libraryAnchorFraction)
        outState.putBundle(STATE_SCREEN, saveScreen())
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingImportConsumed = false
        // The onboarding completion callback consumes the latest incoming intent.
        if (hostModel.onboardingDone()) consumeIncomingImport()
    }

    private fun consumeIncomingImport(): Boolean {
        if (incomingImportConsumed) return false
        val intent = intent ?: return false
        when (intent.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW -> Unit
            else -> return false
        }
        incomingImportConsumed = true
        val uris = importUris(intent)
        if (uris.isEmpty()) {
            showLibrary()
            importMessage("没有可读取的书籍文件，请在文件管理器中选择 TXT / EPUB 后分享")
        } else {
            startImport(null, uris)
        }
        return true
    }

    private fun resumeReadingOrLibrary() {
        if (consumeIncomingImport()) return
        val resume = hostModel.resumeBook()
        if (resume != null) {
            openBook(resume)
        } else {
            showLibrary()
        }
    }

    private fun saveScreen() = restoredScreen?.let(::Bundle) ?: Bundle().apply {
        putString(STATE_ROUTE, when (val page = screen) {
            is LibraryView -> "library"
            is LoadingView -> "loading"
            is ReaderView -> "reader"
            is ReaderMenuView -> {
                putBoolean(STATE_AUTO, page.autoOnReturn)
                "readerMenu"
            }
            is TocView -> "toc"
            is BookmarkView -> "bookmarks"
            is AllBookmarksView -> "allBookmarks"
            is BookMenuView -> {
                putString(STATE_BOOK, page.name)
                "bookMenu"
            }
            is ReadingStatsView -> "stats"
            is SettingsView -> {
                putFloat(STATE_SETTINGS_SCROLL, page.scrollRatio())
                "settings"
            }
            is BackupView -> "backup"
            is TransferHubView -> "transfer"
            is ImportView -> "import"
            is UploadView -> "upload"
            is OnboardingView -> if (hostModel.onboardingDone()) "guide" else null
            else -> null
        })
        putBoolean(STATE_FROM_READER, readerView != null)
        if (screen is LoadingView || screen == null) {
            val request = when (val state = hostModel.openState.value) {
                is OpenState.Loading -> state.request
                is OpenState.Ready -> state.request
                else -> null
            }
            if (request != null) {
                putString(STATE_ROUTE, "loading")
                putString(STATE_BOOK, request.name)
                putInt(STATE_CHAPTER, request.chapter)
                putInt(STATE_OFFSET, request.offset)
            }
        }
    }

    private fun restoreScreen(state: Bundle?): Boolean {
        val route = state?.getString(STATE_ROUTE) ?: return false
        when {
            route == "loading" -> {
                if (hostModel.openState.value is OpenState.Idle) {
                    val name = state.getString(STATE_BOOK) ?: return false
                    openBookAt(name, state.getInt(STATE_CHAPTER, -1), state.getInt(STATE_OFFSET))
                }
            }
            state.getBoolean(STATE_FROM_READER) -> {
                if (hostModel.openState.value is OpenState.Idle) {
                    val name = hostModel.resumeBook() ?: return false
                    openBook(name)
                }
                restoredScreen = state
            }
            else -> setScreen(restorePage(state, null) ?: return false)
        }
        return true
    }

    private fun restorePage(state: Bundle, reader: ReaderView?, book: Book? = null): Screen? {
        val back = Runnable { if (reader != null) setScreen(reader) else showLibrary() }
        fun settingsPage() = SettingsView(this, back, state.getFloat(STATE_SETTINGS_SCROLL, -1f))
        return when (state.getString(STATE_ROUTE)) {
            "library" -> LibraryView(this)
            "reader" -> reader
            "readerMenu" -> ReaderMenuView(this, checkNotNull(reader), checkNotNull(book), state.getBoolean(STATE_AUTO))
            "toc" -> {
                checkNotNull(reader)
                TocView(this, book, reader.chapterIndex(), TocView.Callback { chapter ->
                    reader.openChapter(chapter)
                    setScreen(reader)
                }, reader)
            }
            "bookmarks" -> BookmarkView(this, checkNotNull(reader), checkNotNull(book), back)
            "allBookmarks" -> AllBookmarksView(this)
            "bookMenu" -> state.getString(STATE_BOOK)?.let { name -> BookMenuView(this, name) }
            "stats" -> ReadingStatsView(this)
            "settings" -> settingsPage()
            "backup" -> BackupView(this, Runnable { setScreen(settingsPage()) })
            "guide" -> OnboardingView(this, Runnable { setScreen(settingsPage()) })
            "transfer" -> TransferHubView(this)
            "import" -> ImportView(this, TransferHubView(this))
            "upload" -> UploadView(this, TransferHubView(this))
            else -> null
        }
    }

    open fun setScreen(next: Screen) {
        val old = screen
        if (old === next) return
        dismissBookSearch()
        if (old is ImportView) importModel.reset()
        if (old is LoadingView && next !is ReaderView && next !is LoadingView && readerView == null) {
            hostModel.closeBook()
        }
        if (old is UploadView && next !is UploadView) stopServer()
        screen = next
        val container = checkNotNull(root)
        if (old != null) {
            old.visibility = View.GONE
            container.removeView(old)
            old.clearModels()
        }
        container.addView(next, FrameLayout.LayoutParams(-1, -1))
        next.visibility = View.VISIBLE
        next.setBackgroundColor(Ui.palette(this)[0])
        next.requestLayout()
        container.requestLayout()
        container.invalidate()
        next.onShown()
        next.requestFocus()
    }

    open fun showLibrary() {
        setScreen(LibraryView(this))
        closeReading()
    }

    private fun closeReading() {
        readerView?.clearModels()
        readerView = null
        restoredScreen = null
        hostModel.closeBook()
    }

    fun openBook(name: String) = openBookAt(name, -1, 0)

    fun openBookAt(name: String, chapter: Int, offset: Int) {
        if (screen !is LoadingView) setScreen(LoadingView(this))
        closeReading()
        hostModel.openBook(name, chapter, offset)
    }

    private fun showOpenState(state: OpenState) {
        if (isFinishing || isDestroyed || hostModel.openState.value !== state) return
        when (state) {
            OpenState.Idle -> Unit
            is OpenState.Loading -> if (screen !is LoadingView) setScreen(LoadingView(this))
            is OpenState.Ready -> {
                if (readerView != null) return
                val reader = ReaderView(this, state.book, state.reader)
                readerView = reader
                val saved = restoredScreen
                restoredScreen = null
                setScreen(saved?.let { restorePage(it, reader, state.book) } ?: reader)
            }
            is OpenState.Failed -> {
                Toast.makeText(this, state.message, Toast.LENGTH_LONG).show()
                showLibrary()
            }
        }
    }

    internal fun showBookSearch(dialog: Dialog) {
        dismissBookSearch()
        bookSearchDialog = dialog
        dialog.show()
    }

    internal fun onBookSearchDismissed(dialog: Dialog) {
        if (bookSearchDialog === dialog) bookSearchDialog = null
    }

    private fun dismissBookSearch() {
        bookSearchDialog?.dismiss()
        bookSearchDialog = null
    }

    open fun applyBrightness() {
        try {
            val params = window.attributes
            val brightness = settings.current.brightness
            params.screenBrightness = if (brightness < 0) -1f else maxOf(0.1f, brightness / 100f)
            window.attributes = params
        } catch (_: Exception) {
        }
    }

    open fun applyThemeBackground() {
        checkNotNull(root).setBackgroundColor(Ui.palette(this)[0])
    }

    open fun pickFolder() {
        try {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivityForResult(picker, REQ_IMPORT_TREE)
        } catch (_: Exception) {
            importMessage("当前手表没有文件夹选择器，请用传书导入")
        }
    }

    open fun pickFiles() {
        try {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/epub+zip", "application/octet-stream"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivityForResult(picker, REQ_IMPORT_FILES)
        } catch (_: Exception) {
            importMessage("当前手表没有文件选择器，请用传书导入")
        }
    }

    open fun pickOtherFiles() {
        try {
            // Some file managers label EPUB as zip/octet-stream. Validate filenames after picking.
            val picker = Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivityForResult(Intent.createChooser(picker, "选择文件管理器（支持多选）"), REQ_IMPORT_FILES)
        } catch (_: Exception) {
            importMessage("没有可用的文件管理器，可在其他文件管理器中多选后分享给 Summer Read")
        }
    }

    private fun importMessage(message: String) {
        runOnUiThread {
            val view = screen as? ImportView
            if (view != null) view.onMessage(message)
            else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_IMPORT_TREE -> data.data?.let { startImport(it, emptyList()) }
            REQ_RESTORE_STATS -> data.data?.let { restoreStats(it) }
            REQ_IMPORT_FILES -> {
                val uris = importUris(data)
                if (uris.isNotEmpty()) startImport(null, uris)
            }
        }
    }

    open fun pickStatsFile() {
        try {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/json", "text/plain", "application/octet-stream"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivityForResult(picker, REQ_RESTORE_STATS)
        } catch (_: Exception) {
            runOnUiThread {
                val message = "当前手表没有文件选择器，请用手机传书页恢复"
                val view = screen as? BackupView
                if (view != null) view.onMessage(message)
                else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restoreStats(uri: Uri) {
        // 恢复必须经过预览 + 用户确认；如果用户已经离开备份页，先回到备份页。
        if (screen !is BackupView) setScreen(BackupView(this, Runnable { recreate() }))
        backupModel.restore(uri)
    }

    open fun cancelImport() {
        (screen as? ImportView)?.cancelImport()
    }

    private fun startImport(tree: Uri?, uris: List<Uri>) {
        if (isFinishing || isDestroyed) return
        if (screen !is ImportView) setScreen(ImportView(this, TransferHubView(this)))
        closeReading()
        (screen as ImportView).startImport(tree, uris)
    }

    private fun holdTransferWifi() {
        if (transferWifiLock?.isHeld == true) return
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager? ?: return
        try {
            val lock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SummerRead:transfer")
            transferWifiLock = lock
            lock.setReferenceCounted(false)
            lock.acquire()
        } catch (_: SecurityException) {
            transferWifiLock = null
        }
    }

    /** 需要时启动传书服务；返回 null 表示端口被占用。 */
    open fun ensureServer(): TransferServer? {
        val existing = server
        if (existing?.isRunning == true) return existing
        existing?.stop()
        server = null
        val transfer = TransferServer(repository.catalog.booksDirectory(), repository.catalog.transferPage(), object : TransferServer.Listener {
            override fun onUploadStarted(name: String?, totalBytes: Long) {
                runOnUiThread { (screen as? UploadView)?.onTransferStarted(name, totalBytes) }
            }

            override fun onUploadProgress(name: String?, progress: Float, bytesRead: Long, totalBytes: Long) {
                runOnUiThread { (screen as? UploadView)?.onTransferProgress(name, progress, bytesRead, totalBytes) }
            }

            override fun onUploadSaved(name: String?) {
                runOnUiThread { (screen as? UploadView)?.onTransferSaved(name) }
            }

            override fun onUploadAborted() {
                runOnUiThread { (screen as? UploadView)?.onTransferAborted() }
            }

            override fun onBookDeleted(name: String?) {
                if (name != null) repository.catalog.onBookDeleted(name)
            }
        })
        server = transfer
        transfer.setAddressProvider { wifiAddress() }
        transfer.setStatsProvider(object : TransferServer.StatsProvider {
            override fun exportJson(): String = repository.backup.exportJson()

            override fun exportCsv(): String = repository.backup.exportCsv()

            override fun importJson(json: String?): ReadingRestoreResult {
                val result: ReadingRestoreResult = repository.backup.restoreText(json)
                return result
            }
        })
        if (!transfer.start()) {
            server = null
            return null
        }
        holdTransferWifi()
        return transfer
    }

    private fun wifiAddress(): String? {
        // Watches can expose Bluetooth proxy, VPN and Wi-Fi interfaces together.
        // Only advertise the address belonging to a real Wi-Fi network.
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager? ?: return null
        for (network in manager.allNetworks) {
            val caps = manager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val links = manager.getLinkProperties(network) ?: continue
            for (link in links.linkAddresses) {
                val ip = link.address
                if (ip is Inet4Address && !ip.isLoopbackAddress && !ip.isLinkLocalAddress) return ip.hostAddress
            }
        }
        return null
    }

    open fun stopServer() {
        transferWifiLock?.let { if (it.isHeld) it.release() }
        transferWifiLock = null
        server?.stop()
        server = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && screen?.handleKey(event.keyCode) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (screen?.handleRotary(event) == true) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onDestroy() {
        viewScope.cancel()
        dismissBookSearch()
        stopServer()
        val old = screen
        screen = null
        root?.removeAllViews()
        old?.clearModels()
        readerView?.clearModels()
        readerView = null
        root = null
        super.onDestroy()
    }

    override fun onPause() {
        screen?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        applyBrightness()
        screen?.onResume()
    }

    open class LoadingView(activity: MainActivity) : Screen(activity) {
        private val brand = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Ui.sp(activity, 28f)
            typeface = Ui.TITLE_FACE
            textAlign = Paint.Align.CENTER
        }
        private val hint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Ui.BODY_FACE
            textSize = Ui.sp(activity, 11f)
            textAlign = Paint.Align.CENTER
        }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val colors = Ui.palette(act)
            canvas.drawColor(colors[0])
            val w = width.toFloat()
            val h = height.toFloat()
            val d = Ui.unit(act)
            brand.color = colors[Ui.C_PRIMARY]
            canvas.drawText("Summer Read", w / 2f, h / 2f - 12 * d, brand)

            val trackWidth = 110 * d
            val trackHeight = 6 * d
            val left = (w - trackWidth) / 2f
            val top = h / 2f + 10 * d
            val radius = trackHeight / 2f
            track.color = colors[Ui.C_SURFACE_HIGH]
            canvas.drawRoundRect(left, top, left + trackWidth, top + trackHeight, radius, radius, track)

            val phase = (SystemClock.uptimeMillis() % 1200L) / 1200f
            val segment = 38 * d
            val segmentX = left - segment + (trackWidth + segment) * phase
            fill.color = colors[Ui.C_PRIMARY]
            canvas.save()
            canvas.clipRect(left, top, left + trackWidth, top + trackHeight)
            canvas.drawRoundRect(segmentX, top, segmentX + segment, top + trackHeight, radius, radius, fill)
            canvas.restore()

            hint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            canvas.drawText("正在打开…", w / 2f, top + 26 * d, hint)
            postInvalidateOnAnimation()
        }
    }

    companion object {
        private const val REQ_IMPORT_TREE = 1201
        private const val REQ_IMPORT_FILES = 1202
        private const val REQ_RESTORE_STATS = 1203
        private const val STATE_IMPORT_CONSUMED = "incomingImportConsumed"
        private const val STATE_SCREEN = "screen"
        private const val STATE_ROUTE = "route"
        private const val STATE_FROM_READER = "fromReader"
        private const val STATE_BOOK = "book"
        private const val STATE_CHAPTER = "chapter"
        private const val STATE_OFFSET = "offset"
        private const val STATE_AUTO = "auto"
        private const val STATE_SETTINGS_SCROLL = "settingsScroll"
        private const val STATE_LIBRARY_SCROLL = "libraryScroll"
        private const val STATE_LIBRARY_ANCHOR = "libraryAnchor"
        private const val STATE_LIBRARY_FRACTION = "libraryFraction"

        /** Merge provider conventions without importing one URI twice. Accept local schemes only. */
        private fun importUris(data: Intent): List<Uri> {
            val unique = LinkedHashSet<Uri>()
            try {
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) addImportUri(unique, clip.getItemAt(i).uri)
                }
                val stream = data.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM)
                if (stream is Uri) addImportUri(unique, stream)
            } catch (_: RuntimeException) {
            }
            try {
                val streams: List<*>? = data.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)
                if (streams != null) {
                    for (stream in streams) {
                        if (stream is Uri) addImportUri(unique, stream)
                    }
                }
            } catch (_: RuntimeException) {
            }
            addImportUri(unique, data.data)
            return unique.toList()
        }

        private fun addImportUri(out: MutableSet<Uri>, uri: Uri?) {
            if (uri == null || out.size >= Limits.MAX_IMPORT_FILES) return
            val scheme = uri.scheme
            if ("content".equals(scheme, ignoreCase = true) || "file".equals(scheme, ignoreCase = true)) {
                out.add(uri.normalizeScheme())
            }
        }

    }
}
