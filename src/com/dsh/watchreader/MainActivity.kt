package com.dsh.watchreader

import com.dsh.srbt.model.BtPermissions
import com.dsh.watchreader.bt.BtService
import com.dsh.watchreader.bt.WatchPublish
import com.dsh.watchreader.repository.ReaderSettings
import android.bluetooth.BluetoothAdapter
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import android.text.TextPaint
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.dsh.watchreader.imports.TransferServer
import com.dsh.watchreader.imports.TransferServerController
import com.dsh.watchreader.imports.UploadView
import com.dsh.watchreader.ui.BackupView
import com.dsh.watchreader.ui.LibraryView
import com.dsh.watchreader.ui.OnboardingView
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.dsh.srbt.BtEngine
import com.dsh.watchreader.imports.ImportIntentHandler
import com.dsh.watchreader.navigation.AppNavigator
import com.dsh.watchreader.navigation.LibraryViewport
import com.dsh.watchreader.navigation.ScreenStateManager
import com.dsh.watchreader.app.SummerReadApp
import com.dsh.watchreader.repository.SettingsRepository
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.viewmodel.BackupViewModel
import com.dsh.watchreader.viewmodel.LibraryViewModel
import com.dsh.watchreader.viewmodel.SettingsViewModel
import com.dsh.watchreader.viewmodel.BookmarksViewModel
import com.dsh.watchreader.viewmodel.BookBookmarkViewModel
import com.dsh.watchreader.viewmodel.ReadingStatsViewModel
import com.dsh.watchreader.viewmodel.BookDetailsViewModel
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
import java.io.File

@Suppress("DEPRECATION")
internal open class MainActivity : ComponentActivity(), ScreenHost {
    @JvmField var root: FrameLayout? = null
    @JvmField var screen: Screen? = null
    @JvmField var server: TransferServer? = null
    @get:JvmName("readingSettingsRepository")
    override val settings: com.dsh.watchreader.repository.ReaderSettings by lazy { SettingsRepository.get(this) }
    @get:JvmName("readerRepository")
    private val composition get() = (application as SummerReadApp).graph
    internal val repository get() = composition.repository
    override val appContext: Context get() = this
    override val currentScreen: Screen? get() = screen
    override val catalog get() = repository.catalog
    override val shelf get() = repository.shelf
    override val books get() = repository.catalog
    override val reading get() = repository.reading
    override val bookmarks get() = repository.bookmarks
    override val collections get() = repository.collections
    override val stats get() = repository.stats
    override val imports get() = repository.imports
    override val backup get() = composition.backup
    override val libraryCache get() = composition.libraryCache
    private val hostModel by lazy {
        model {
            ReaderHostViewModel(
                repository.catalog, repository.shelf, repository.collections, repository.reading,
                repository.bookmarks, settings, repository::newReadingSession,
            )
        }
    }
    override val importModel by lazy { model { ImportViewModel(repository.imports) } }
    override val backupModel by lazy {
        model { BackupViewModel(composition.backup) { file -> sendBackupToLink(file) } }
    }
    override fun libraryModel() = model {
        LibraryViewModel(
            repository.catalog,
            repository.shelf,
            repository.stats,
            repository.collections,
            libraryExpanded,
            composition.libraryCache,
        )
    }
    override fun bookmarksModel() = model { BookmarksViewModel(repository.catalog, repository.bookmarks) }
    override fun bookBookmarksModel(name: String) = model { BookBookmarkViewModel(repository.bookmarks, name) }
    override fun statsModel() = model { ReadingStatsViewModel(repository.catalog, repository.stats, repository.collections) }
    override fun bookDetailsModel(name: String) = model {
        BookDetailsViewModel(repository.catalog, repository.collections, name)
    }
    override fun settingsModel() = model { SettingsViewModel(SettingsRepository.get(this)) }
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
    override var libraryScroll: Int = 0
    override var libraryAnchor: String? = null
    override var libraryAnchorFraction: Float = 0f

    /** 已展开的合集 key；书架页每次重建，展开状态跟 Activity 走。 */
    override var libraryExpanded: MutableSet<String> = LinkedHashSet()

    private var transferController: TransferServerController? = null
    private val btShelfListener = object : BtEngine.Listener {
        private val seenCompleted = HashSet<String>()

        override fun onTasksChanged(tasks: List<com.dsh.srbt.model.TransferTask>) {
            val completed = tasks.filter {
                it.direction == com.dsh.srbt.model.TaskDirection.RECEIVE && it.state == com.dsh.srbt.model.TaskState.COMPLETED
            }.map { it.id }
            val fresh = completed.filter { seenCompleted.add(it) }
            if (fresh.isNotEmpty()) {
                runOnUiThread { (screen as? LibraryView)?.refreshShelfNow() }
            }
        }
    }

    private val transferListener = object : TransferServer.Listener {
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
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 上次恢复可能停在书籍写入/偏好替换/回滚中间；必须在任何页面读取数据前
        // 处理完持久化日志。失败时保留日志和快照，并在界面上明确告知。
        val recovery = composition.startupRecovery
        if (recovery?.handled == true) {
            Toast.makeText(this, recovery.message, Toast.LENGTH_LONG).show()
        }
        setupBluetooth()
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
        // 书架只在可见时关心蓝牙接收完成事件；add/remove 必须成对，
        // BtEngine.addListener 自身按对象去重，重复 onStart 不会产生重复回调。
        BtEngine.get(this).addListener(btShelfListener)
    }

    override fun onStop() {
        BtEngine.get(this).removeListener(btShelfListener)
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

    override fun setScreen(next: Screen) = navigator.setScreen(next)

    override fun showLibrary() = navigator.showLibrary()

    override fun openBook(name: String) = navigator.openBook(name)

    override fun openBookAt(name: String, chapter: Int, offset: Int) = navigator.openBookAt(name, chapter, offset)

    override fun openBookAt(name: String, chapter: Int, offset: Int, auto: Boolean) =
        navigator.openBookAt(name, chapter, offset, auto)

    override fun openBookFrom(name: String, chapter: Int, offset: Int, onExit: () -> Unit) =
        navigator.openBookFrom(name, chapter, offset, onExit)

    override fun openBookmarkPreview(name: String, chapter: Int, offset: Int, onExit: () -> Unit) =
        navigator.openBookmarkPreview(name, chapter, offset, onExit)

    override val readingFromLibrary: Boolean get() = navigator.readingFromLibrary

    override fun leaveReading() = navigator.leaveReading()

    private fun showOpenState(state: OpenState) = navigator.showOpenState(state)

    override fun showBookSearch(dialog: Dialog) {
        dismissBookSearch()
        bookSearchDialog = dialog
        dialog.show()
    }

    override fun onBookSearchDismissed(dialog: Dialog) {
        if (bookSearchDialog === dialog) bookSearchDialog = null
    }

    internal fun dismissBookSearch() {
        bookSearchDialog?.dismiss()
        bookSearchDialog = null
    }

    override fun applyBrightness() {
        try {
            val params = window.attributes
            val brightness = settings.current.brightness
            params.screenBrightness = if (brightness < 0) -1f else maxOf(0.1f, brightness / 100f)
            window.attributes = params
        } catch (error: Exception) {
            AppLog.d("Activity", "apply brightness failed ${AppLog.errorClass(error)}")
        }
    }

    override fun applyThemeBackground() {
        checkNotNull(root).setBackgroundColor(Ui.palette(this)[0])
    }

    override fun pickFolder() = importHandler.pickFolder()

    override fun pickFiles() = importHandler.pickFiles()

    override fun pickOtherFiles() = importHandler.pickOtherFiles()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (data != null && importHandler.onActivityResult(requestCode, resultCode, data)) return
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_RESTORE_STATS -> data.data?.let { restoreStats(it) }
            REQ_BACKUP_CREATE -> data.data?.let { uri ->
                showBackupView()
                backupModel.exportSelected(uri)
            }
            REQ_BACKUP_OPEN -> data.data?.let { uri ->
                showBackupView()
                backupModel.restoreFrom(uri)
            }
        }
    }

    private fun showBackupView() {
        if (screen !is BackupView) setScreen(BackupView(this, Runnable { recreate() }))
    }

    /** 全量备份：优先 SAF 保存；没有文件选择器时明确回退到下载目录。 */
    override fun pickBackupDestination() {
        try {
            val name = backupModel.suggestedBackupName()
            val picker = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, name)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            startActivityForResult(picker, REQ_BACKUP_CREATE)
        } catch (_: Exception) {
            runOnUiThread {
                val message = "当前手表没有文件选择器，改为保存到下载目录"
                val view = screen as? BackupView
                if (view != null) view.onMessage(message)
                else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                backupModel.exportSelectedToDownloads()
            }
        }
    }

    /** 恢复：选择 ZIP 或旧版 JSON。 */
    override fun pickBackupFile() {
        try {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("application/zip", "application/json", "application/octet-stream", "text/plain"),
                )
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivityForResult(picker, REQ_BACKUP_OPEN)
        } catch (_: Exception) {
            runOnUiThread {
                val message = "当前手表没有文件选择器，请用手机传书页恢复"
                val view = screen as? BackupView
                if (view != null) view.onMessage(message)
                else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun requestBtPermissions() {
        val permissions = (BtPermissions.requiredForScan(this) + BtPermissions.requiredForNotifications(this))
            .distinct()
        requestPermissions(permissions.toTypedArray(), REQ_BT_PERMISSION)
    }

    override fun requestEnableBluetooth() {
        try {
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ENABLE)
        } catch (error: Exception) {
            Toast.makeText(this, "无法打开蓝牙开关", Toast.LENGTH_SHORT).show()
        }
    }

    /** 备份页一键发送：队列里保留本地 ZIP，连接手机后自动续传。 */
    private fun sendBackupToLink(file: File) {
        val engine = BtEngine.get(applicationContext)
        if (engine.isAdapterEnabled() && BtPermissions.canConnect(this)) {
            BtService.start(this)
            if (!engine.snapshot().listening) engine.startListening()
        }
        engine.enqueueBackup(file)
    }

    private fun setupBluetooth() {
        val app = applicationContext
        val engine = BtEngine.get(this)
        engine.setReceiveSizeLimit(WatchPublish::receiveLimit)
        // Use the application context only: the engine can outlive this Activity via the
        // foreground service, and a bound Activity reference here would leak it.
        engine.publishCallback = { task, temp -> WatchPublish.publish(composition.bookFiles, task, temp) }
        if (engine.wantsListening() && BtPermissions.canConnect(this) && engine.isAdapterEnabled()) {
            BtService.start(this)
            engine.startListening()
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

    override fun currentServer(): TransferServer? = server

    override fun isCurrent(screen: Screen): Boolean = this.screen === screen

    override fun showMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            showMessage(url)
        }
    }

    override fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "未知"
    } catch (_: Exception) {
        "未知"
    }

    open fun cancelImport() = importHandler.cancelImport()

    /** 需要时启动传书服务；返回 null 表示端口被占用。 */
    override fun ensureServer(): TransferServer? {
        val controller = transferController ?: TransferServerController(
            this, repository.catalog, composition.backup, transferListener,
        ).also { transferController = it }
        val transfer = controller.ensure()
        server = transfer
        return transfer
    }

    override fun stopServer() {
        transferController?.stop()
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
        // 配置变更、正常退出和进程终止都会走到这里；Activity 级作用域和视图必须释放。
        // 打开中的 Book 由 ViewModel 持有：配置变更时 ViewModel 存活，书籍不会被误关；
        // 正常退出时 ComponentActivity 随后清空 ViewModelStore，由 ReadingViewModel.onCleared
        // 把 BookLease 的关闭任务交给进程级清理作用域。传书服务绑定 Activity 实例，重建后
        // 由 UploadView 重新 ensureServer()，旧服务在这里完整停止。
        val changing = isChangingConfigurations
        BtEngine.get(this).removeListener(btShelfListener)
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

    internal class LoadingView(host: ScreenHost) : Screen(host) {
        private val brand = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Ui.sp(context, 28f)
            typeface = Ui.TITLE_FACE
            textAlign = Paint.Align.CENTER
        }
        private val hint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Ui.BODY_FACE
            textSize = Ui.sp(context, 11f)
            textAlign = Paint.Align.CENTER
        }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val colors = Ui.palette(context)
            canvas.drawColor(colors[0])
            val w = width.toFloat()
            val h = height.toFloat()
            val d = Ui.unit(context)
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
            // 打开书籍时才会出现；30fps 已足够，没必要跟着 60/120Hz 屏幕全速重绘。
            postInvalidateDelayed(33L)
        }
    }

    companion object {
        private const val REQ_RESTORE_STATS = 1203
        private const val REQ_BACKUP_CREATE = 1206
        private const val REQ_BACKUP_OPEN = 1207
        private const val REQ_BT_PERMISSION = 1204
        private const val REQ_BT_ENABLE = 1205
    }
}
