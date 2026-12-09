package com.dsh.watchreader.repository

import android.content.Context
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.backup.ReadingBackupManager
import com.dsh.watchreader.backup.ReadingBackupRepository

internal data class ReadingProgress(val chapter: Int, val offset: Int, val percent: Int, val title: String, val lastRead: Long)

internal data class ShelfBook(val name: String, val pinned: Boolean, val progress: ReadingProgress, val seconds: Int)

/** Assembles storage implementations using only the application context. */
internal class ReaderRepository(context: Context) {
    private val app = context.applicationContext
    private val files = BookFiles(app)
    val reading = ReadingProgressRepository(app, files)
    val catalog = CatalogRepository(app, files, reading)
    val bookmarks: BookmarkStore = BookmarkRepository(app)
    val imports: BookImportStore = BookImportRepository(app, files)
    private val statistics = ReadingStatsRepository(app)
    val stats: ReadingStatisticsStore = statistics
    val backup: ReadingBackupStore = ReadingBackupManager(app, files, ReadingBackupRepository(app))
    val shelf: ShelfPreferencesStore = ShelfPreferencesRepository(ShelfPreferences(app))
}
