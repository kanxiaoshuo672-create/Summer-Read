package com.dsh.watchreader.navigation

import android.os.Bundle

/** 书架恢复所需的滚动锚点。 */
internal data class LibraryViewport(
    val scroll: Int = 0,
    val anchor: String? = null,
    val fraction: Float = 0f,
)

/** 可序列化的页面状态，不持有 View/Activity。 */
internal data class ScreenSnapshot(
    val route: String,
    val fromReader: Boolean = false,
    val book: String? = null,
    val chapter: Int = -1,
    val offset: Int = 0,
    val auto: Boolean = false,
    val settingsScroll: Float = -1f,
    /** 阅读记录页：标题与要统计的书名（单本或合集分卷）。 */
    val title: String? = null,
    val books: List<String> = emptyList(),
)

internal data class RestoredUiState(
    val screen: ScreenSnapshot?,
    val library: LibraryViewport,
    val importConsumed: Boolean,
)

/**
 * Activity 重建状态的唯一序列化点。
 *
 * 只保存路由和最小参数；真正的 Screen 构造由 AppNavigator 完成，避免状态
 * 保存逻辑与页面创建逻辑继续堆在 MainActivity。
 */
internal class ScreenStateManager {
    private var pendingPage: ScreenSnapshot? = null

    fun holdPendingPage(snapshot: ScreenSnapshot) {
        pendingPage = snapshot
    }

    fun clearPendingPage() {
        pendingPage = null
    }

    fun hasPendingPage(): Boolean = pendingPage != null

    fun pendingSnapshot(): ScreenSnapshot? = pendingPage

    fun write(outState: Bundle, current: ScreenSnapshot?, library: LibraryViewport, importConsumed: Boolean) {
        outState.putBoolean(STATE_IMPORT_CONSUMED, importConsumed)
        outState.putInt(STATE_LIBRARY_SCROLL, library.scroll)
        outState.putString(STATE_LIBRARY_ANCHOR, library.anchor)
        outState.putFloat(STATE_LIBRARY_FRACTION, library.fraction)
        val snapshot = pendingPage ?: current ?: return
        outState.putBundle(STATE_SCREEN, toBundle(snapshot))
    }

    fun read(source: Bundle?): RestoredUiState = RestoredUiState(
        screen = source?.getBundle(STATE_SCREEN)?.let(::fromBundle),
        library = LibraryViewport(
            scroll = source?.getInt(STATE_LIBRARY_SCROLL, 0) ?: 0,
            anchor = source?.getString(STATE_LIBRARY_ANCHOR),
            fraction = source?.getFloat(STATE_LIBRARY_FRACTION, 0f) ?: 0f,
        ),
        importConsumed = source?.getBoolean(STATE_IMPORT_CONSUMED, false) ?: false,
    )

    fun toBundle(snapshot: ScreenSnapshot): Bundle = Bundle().apply {
        putString(STATE_ROUTE, snapshot.route)
        putBoolean(STATE_FROM_READER, snapshot.fromReader)
        snapshot.book?.let { putString(STATE_BOOK, it) }
        putInt(STATE_CHAPTER, snapshot.chapter)
        putInt(STATE_OFFSET, snapshot.offset)
        putBoolean(STATE_AUTO, snapshot.auto)
        putFloat(STATE_SETTINGS_SCROLL, snapshot.settingsScroll)
        snapshot.title?.let { putString(STATE_TITLE, it) }
        if (snapshot.books.isNotEmpty()) putStringArrayList(STATE_BOOKS, ArrayList(snapshot.books))
    }

    fun fromBundle(bundle: Bundle): ScreenSnapshot? {
        val route = bundle.getString(STATE_ROUTE) ?: return null
        return ScreenSnapshot(
            route = route,
            fromReader = bundle.getBoolean(STATE_FROM_READER, false),
            book = bundle.getString(STATE_BOOK),
            chapter = bundle.getInt(STATE_CHAPTER, -1),
            offset = bundle.getInt(STATE_OFFSET, 0),
            auto = bundle.getBoolean(STATE_AUTO, false),
            settingsScroll = bundle.getFloat(STATE_SETTINGS_SCROLL, -1f),
            title = bundle.getString(STATE_TITLE),
            books = bundle.getStringArrayList(STATE_BOOKS)?.toList() ?: emptyList(),
        )
    }

    private companion object {
        const val STATE_IMPORT_CONSUMED = "incomingImportConsumed"
        const val STATE_SCREEN = "screen"
        const val STATE_ROUTE = "route"
        const val STATE_FROM_READER = "fromReader"
        const val STATE_BOOK = "book"
        const val STATE_CHAPTER = "chapter"
        const val STATE_OFFSET = "offset"
        const val STATE_AUTO = "auto"
        const val STATE_SETTINGS_SCROLL = "settingsScroll"
        const val STATE_TITLE = "recordTitle"
        const val STATE_BOOKS = "recordBooks"
        const val STATE_LIBRARY_SCROLL = "libraryScroll"
        const val STATE_LIBRARY_ANCHOR = "libraryAnchor"
        const val STATE_LIBRARY_FRACTION = "libraryFraction"
    }
}
