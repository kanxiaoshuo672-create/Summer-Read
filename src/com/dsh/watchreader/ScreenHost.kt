package com.dsh.watchreader

import com.dsh.watchreader.imports.TransferServer
import android.app.Dialog
import android.content.Context
import com.dsh.watchreader.backup.ReadingBackupStore
import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.BookImportStore
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ShelfPreferencesStore
import com.dsh.watchreader.repository.ReaderSettings
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingStateStore
import com.dsh.watchreader.repository.ReadingStatisticsSource
import com.dsh.watchreader.repository.TransferBookStore
import com.dsh.watchreader.viewmodel.BackupViewModel
import com.dsh.watchreader.viewmodel.BookBookmarkViewModel
import com.dsh.watchreader.viewmodel.BookDetailsViewModel
import com.dsh.watchreader.viewmodel.BookmarksViewModel
import com.dsh.watchreader.viewmodel.ImportViewModel
import com.dsh.watchreader.viewmodel.LibrarySnapshotCache
import com.dsh.watchreader.viewmodel.LibraryViewModel
import com.dsh.watchreader.viewmodel.ReadingStatsViewModel
import com.dsh.watchreader.viewmodel.SettingsViewModel

/**
 * 页面能看到的宿主能力。
 *
 * 只暴露页面真正需要的导航、设置、仓储接口和系统动作；页面不再持有 MainActivity，
 * 因此无法顺手访问 Activity 的任意字段。实现只有 AppCompositionRoot 所在应用层
 * 的 MainActivity，页面测试可以注入最小替身。
 */
internal interface ScreenHost {
    val appContext: Context
    val settings: ReaderSettings
    val currentScreen: Screen?

    val catalog: BookCatalog
    val shelf: ShelfPreferencesStore
    val books: TransferBookStore
    val reading: ReadingStateStore
    val bookmarks: BookmarkStore
    val collections: ReadingCollectionSource
    val stats: ReadingStatisticsSource
    val imports: BookImportStore
    val backup: ReadingBackupStore
    val libraryCache: LibrarySnapshotCache

    val backupModel: BackupViewModel
    val importModel: ImportViewModel
    fun libraryModel(): LibraryViewModel
    fun bookmarksModel(): BookmarksViewModel
    fun bookBookmarksModel(name: String): BookBookmarkViewModel
    fun statsModel(): ReadingStatsViewModel
    fun bookDetailsModel(name: String): BookDetailsViewModel
    fun settingsModel(): SettingsViewModel

    // ---------------------------------------------------------------- 导航
    fun setScreen(next: Screen)
    fun showLibrary()
    fun openBook(name: String)
    fun openBookAt(name: String, chapter: Int, offset: Int)
    fun openBookAt(name: String, chapter: Int, offset: Int, auto: Boolean)

    /** 从非书架页面打开阅读；退出时回到 [onExit] 指定的来源界面。 */
    fun openBookFrom(name: String, chapter: Int, offset: Int, onExit: () -> Unit)

    /** 全局书签预览：只读进度，退出时回到 [onExit] 指定的书签列表。 */
    fun openBookmarkPreview(name: String, chapter: Int, offset: Int, onExit: () -> Unit)

    /** 当前阅读会话是否从书架打开；其他入口返回上级页面。 */
    val readingFromLibrary: Boolean

    /** 退出阅读：从书架打开则回书架，否则回到打开阅读的来源界面。 */
    fun leaveReading()
    fun isCurrent(screen: Screen): Boolean
    fun showMessage(message: String)
    fun openUrl(url: String)
    fun appVersion(): String

    // ---------------------------------------------------------------- 页面状态
    var libraryScroll: Int
    var libraryAnchor: String?
    var libraryAnchorFraction: Float
    var libraryExpanded: MutableSet<String>

    // ---------------------------------------------------------------- 系统动作
    fun requestBtPermissions()
    fun requestEnableBluetooth()
    fun applyBrightness()
    fun applyThemeBackground()
    fun ensureServer(): TransferServer?
    fun currentServer(): TransferServer?
    fun stopServer()
    fun pickFolder()
    fun pickFiles()
    fun pickOtherFiles()
    fun pickBackupFile()
    fun pickBackupDestination()
    fun showBookSearch(dialog: Dialog)
    fun onBookSearchDismissed(dialog: Dialog)
}
