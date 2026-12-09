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
import android.os.SystemClock
import android.text.TextPaint
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.dsh.watchreader.imports.ImportIntentHandler
import com.dsh.watchreader.navigation.AppNavigator
import com.dsh.watchreader.navigation.LibraryViewport
import com.dsh.watchreader.navigation.ScreenStateManager
import com.dsh.watchreader.repository.ReaderRepository
import com.dsh.watchreader.repository.SettingsRepository
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.diagnostics.AppLog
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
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
        model { ReaderHostViewModel(repository.catalog, repository.reading, repository.bookmarks, settings, repository::newReadingSession) }
    }
    internal val importModel by lazy { model { ImportViewModel(repository.imports) } }
    internal val backupModel by lazy { model { BackupViewModel(repository.backup) } }
    internal fun libraryModel() = model { LibraryViewModel(repository.catalog, repository.shelf, repository.stats) }
    internal fun bookmarksModel() = model { BookmarksViewModel(repository.catalog, repository.bookmarks) }
    internal fun bookBookmarksModel(name: String) = model { BookBookmarkViewModel(repository.bookmarks, name) }
    internal fun statsModel() = model { ReadingStatsViewModel(repository.catalog, repository.stats) }
    internal fun bookDetailsModel(name: String) = model { BookDetailsViewModel(repository.catalog, name) }
    internal fun bookSearchModel(name: String) = model { BookSearchViewModel(repository.catalog, name) }
    /**
     * Activity 级 UI 作用域：只承载 openState 收集这类主线程任务，onDestroy 统一取消。
     * 单个子任务失败由 SupervisorJob 隔离，异常写入统一日志，不会静默消失。
     */
    private val viewScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, error ->
            if (error !is CancellationException) {
                AppLog.e("Activity", "ui scope failed ${AppLog.errorClass(error)}", error)
            }
        },
    )
    private val screenState = ScreenStateManager()
    private val navigator by lazy {
        AppNavigator(this, hostModel, importModel, screenState)
    }
    private val importHandler by lazy { ImportIntentHandler(this, navigator) }
    private var bookSearchDialog: Dialog? = null
    private var renderOpening: Job? = null
    @JvmField var libraryScroll: Int = 0
    @JvmField var libraryAnchor: String? = null
    @JvmField var libraryAnchorFraction: Float = 0f

    private var transferWifiLock: WifiManager.WifiLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val container = FrameLayout(this)
        root = container
        setContentView(container)
        applyThemeBackground()
        val restored = screenState.read(savedInstanceState)
        importHandler.restoreConsumed(restored.importConsumed)
        libraryScroll = restored.library.scroll
        libraryAnchor = restored.library.anchor
        libraryAnchorFraction = restored.library.fraction
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (navigator.handleBack()) return
                isEnabled = false
                try {
                    onBackPressedDispatcher.onBackPressed()
                } finally {
                    isEnabled = true
                }
            }
        })
        if (!hostModel.onboardingDone()) {
            setScreen(OnboardingView(this, Runnable {
                hostModel.finishOnboarding()
                if (!importHandler.consume()) navigator.restoreOrResume(null)
            }))
        } else if (!importHandler.consume()) {
            navigator.restoreOrResume(restored.screen)
        }
    }

    override fun onStart() {
        super.onStart()
        // 防御重复 onStart：先取消上一份收集，避免两个 openState 收集同时创建 ReaderView。
        renderOpening?.cancel()
        renderOpening = viewScope.launch { hostModel.openState.collect(::showOpenState) }
    }

    override fun onStop() {
        renderOpening?.cancel()
        renderOpening = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        screenState.write(
            outState,
            navigator.currentSnapshot(),
            LibraryViewport(libraryScroll, libraryAnchor, libraryAnchorFraction),
            importHandler.consumed,
        )
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        importHandler.resetConsumed()
        // The onboarding completion callback consumes the latest incoming intent.
        if (hostModel.onboardingDone()) importHandler.consume()
    }

    open fun setScreen(next: Screen) = navigator.setScreen(next)

    open fun showLibrary() = navigator.showLibrary()

    fun openBook(name: String) = navigator.openBook(name)

    fun openBookAt(name: String, chapter: Int, offset: Int) = navigator.openBookAt(name, chapter, offset)

    private fun showOpenState(state: OpenState) = navigator.showOpenState(state)

    internal fun showBookSearch(dialog: Dialog) {
        dismissBookSearch()
        bookSearchDialog = dialog
        dialog.show()
    }

    internal fun onBookSearchDismissed(dialog: Dialog) {
        if (bookSearchDialog === dialog) bookSearchDialog = null
    }

    internal fun dismissBookSearch() {
        bookSearchDialog?.dismiss()
        bookSearchDialog = null
    }

    open fun applyBrightness() {
        try {
            val params = window.attributes
            val brightness = settings.current.brightness
            params.screenBrightness = if (brightness < 0) -1f else maxOf(0.1f, brightness / 100f)
            window.attributes = params
        } catch (error: Exception) {
            AppLog.d("Activity", "apply brightness failed ${AppLog.errorClass(error)}")
        }
    }

    open fun applyThemeBackground() {
        checkNotNull(root).setBackgroundColor(Ui.palette(this)[0])
    }

    open fun pickFolder() = importHandler.pickFolder()

    open fun pickFiles() = importHandler.pickFiles()

    open fun pickOtherFiles() = importHandler.pickOtherFiles()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (data != null && importHandler.onActivityResult(requestCode, resultCode, data)) return
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_RESTORE_STATS) data.data?.let { restoreStats(it) }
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

    open fun cancelImport() = importHandler.cancelImport()

    private fun holdTransferWifi() {
        if (transferWifiLock?.isHeld == true) return
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager? ?: return
        var lock: WifiManager.WifiLock? = null
        try {
            lock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SummerRead:transfer")
            lock.setReferenceCounted(false)
            lock.acquire()
            transferWifiLock = lock
        } catch (error: Exception) {
            try {
                lock?.release()
            } catch (releaseError: Exception) {
                AppLog.d("Activity", "wifi lock cleanup failed ${AppLog.errorClass(releaseError)}")
            }
            transferWifiLock = null
            AppLog.w("Activity", "wifi lock unavailable ${AppLog.errorClass(error)}")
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
            AppLog.w("Activity", "transfer server failed to start")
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
        transferWifiLock?.let {
            try {
                if (it.isHeld) it.release()
            } catch (error: Exception) {
                AppLog.w("Activity", "wifi lock release failed ${AppLog.errorClass(error)}")
            }
        }
        transferWifiLock = null
        val stopped = server
        server = null
        stopped?.stop()
        if (stopped != null) AppLog.d("Activity", "transfer server stopped")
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
        // 配置变更、正常退出和进程终止都会走到这里；Activity 级作用域和视图必须释放。
        // 打开中的 Book 由 ViewModel 持有：配置变更时 ViewModel 存活，书籍不会被误关；
        // 正常退出时 ComponentActivity 随后清空 ViewModelStore，由 ReadingViewModel.onCleared
        // 把 BookLease 的关闭任务交给进程级清理作用域。传书服务绑定 Activity 实例，重建后
        // 由 UploadView 重新 ensureServer()，旧服务在这里完整停止。
        val changing = isChangingConfigurations
        viewScope.cancel()
        dismissBookSearch()
        stopServer()
        navigator.releaseViews()
        val old = screen
        screen = null
        root?.removeAllViews()
        old?.clearModels()
        root = null
        AppLog.d("Activity", "destroyed changingConfigurations=$changing")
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
        private const val REQ_RESTORE_STATS = 1203
    }
}
