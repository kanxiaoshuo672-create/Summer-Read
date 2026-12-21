package com.dsh.watchreader.backup

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingPreferenceKeys
import java.io.File

/** 新版完整备份的格式常量；与旧版阅读数据 JSON 的 format 1/2 完全独立。 */
internal object FullBackupFormat {
    const val APP_NAME = "Summer Read"
    const val ID = "summer-read-full"
    const val VERSION = 1
    const val MANIFEST = "manifest.json"
    const val DATA_DIR = "data/"
    const val BOOKS_DIR = "books/"
    const val PLATFORM = "android"

    const val CATEGORY_STATS = "READING_STATS"
    const val CATEGORY_PROGRESS = "READING_PROGRESS"
}

internal fun bookFormatOf(name: String): String =
    if (name.endsWith(".epub", ignoreCase = true)) "EPUB" else "TXT"

/** manifest 中记录的每一个 ZIP 条目。 */
internal data class BackupManifestFile(
    val path: String,
    val size: Long,
    val sha256: String,
    val category: BackupCategory,
    val bookName: String? = null,
    val bookFormat: String? = null,
)

internal data class FullBackupManifest(
    val formatVersion: Int,
    val backupId: String,
    val createdAt: Long,
    val createdAtText: String,
    val timeZone: String,
    val appVersion: String,
    val platform: String,
    val categories: List<BackupCategory>,
    val counts: Map<BackupCategory, Int>,
    val files: List<BackupManifestFile>,
    val bookBytes: Long,
)

/** 书籍文件身份：恢复时用完整 SHA-256 判断“同名同内容/同名不同内容”。 */
internal data class BackupBookIdentity(
    val name: String,
    val format: String,
    val sizeBytes: Long,
    val sha256: String,
    val contentFingerprint: String?,
)

internal data class BackupShelfBook(
    val identity: BackupBookIdentity,
    val pinned: Boolean,
    val collection: String?,
)

internal data class ShelfBackup(
    val books: List<BackupShelfBook>,
    val order: List<String>,
    val collections: List<ReadingCollection>,
    val autoIgnored: List<String>,
)

internal data class StatsBookSeconds(
    val name: String,
    val seconds: Int,
    val bookId: String? = null,
)

internal data class StatsLastPercent(
    val name: String,
    val percent: Int,
    val bookId: String? = null,
)

internal data class StatsBackup(
    val totalSeconds: Int,
    val days: List<ReadingBackupDay>,
    val books: List<StatsBookSeconds>,
    val dayBooks: List<ReadingBackupDayBook>,
    val lastPercent: List<StatsLastPercent>,
) {
    val recordCount: Int get() = days.size + books.size + dayBooks.size + lastPercent.size
}

internal data class BookmarkBookBackup(
    val identity: BackupBookIdentity,
    val bookmarks: List<Bookmark>,
)

internal data class BookmarkPendingBackup(
    val identity: BackupBookIdentity,
    val reason: PendingReason,
    val bookmarks: List<Bookmark>,
    val backupId: String?,
    val importedAt: Long,
)

internal data class BookmarksBackup(
    val books: List<BookmarkBookBackup>,
    val pending: List<BookmarkPendingBackup> = emptyList(),
) {
    val bookmarkCount: Int get() = books.sumOf { it.bookmarks.size } + pending.sumOf { it.bookmarks.size }
    val bookCount: Int get() = books.size
}

internal data class ProgressBookBackup(
    val identity: BackupBookIdentity,
    val progress: ReadingBackupProgress,
)

internal data class ProgressBackup(
    val books: List<ProgressBookBackup>,
    val lastBookName: String?,
    val lastBookProgress: ReadingBackupProgress?,
    val readingActive: Boolean,
    val pending: List<ReadingBackupPending> = emptyList(),
) {
    val progressCount: Int get() = books.size
}

/** 设置项在 JSON 中的原始类型；只有 int/bool 是当前应用认识的类型。 */
internal data class SettingBackupEntry(
    val key: String,
    val type: String,
    val value: Any,
) {
    val intValue: Int? get() = value as? Int
    val boolValue: Boolean? get() = value as? Boolean
    val longValue: Long? get() = value as? Long
    val textValue: String? get() = value as? String
}

internal data class SettingsBackup(
    val entries: List<SettingBackupEntry>,
) {
    val count: Int get() = entries.size

    fun get(key: String): SettingBackupEntry? = entries.firstOrNull { it.key == key }
}

/** 导出前的内存快照；书籍内容仍留在原文件，导出时再流式读取并校验。 */
internal data class FullBackupSnapshot(
    val selection: BackupSelection,
    val createdAt: Long,
    val createdAtText: String,
    val timeZone: String,
    val readerPrefs: Map<String, Any?>,
    val shelfViewPrefs: Map<String, Any?>,
    val shelf: ShelfBackup?,
    val stats: StatsBackup?,
    val bookmarks: BookmarksBackup?,
    val progress: ProgressBackup?,
    val settings: SettingsBackup?,
    val books: List<BackupBookFile>,
) {
    val totalBookBytes: Long get() = books.sumOf { it.sizeBytes }
}

/** 快照中的书籍文件；[modifiedAt] 用来在真正写入 ZIP 前确认文件没有被替换。 */
internal data class BackupBookFile(
    val name: String,
    val format: String,
    val file: File,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val sha256: String,
    val contentFingerprint: String?,
)

/** 备份内容预览（导出前），只统计实际选中的类别。 */
internal data class BackupContentPreview(
    val selection: BackupSelection,
    val createdAt: Long,
    val categories: List<BackupCategory>,
    val counts: Map<BackupCategory, Int>,
    val bookCount: Int,
    val bookBytes: Long,
    val dataBytesEstimate: Long,
    val warnings: List<String> = emptyList(),
)

internal data class FullBackupExportResult(
    val ok: Boolean,
    val message: String,
    val fileName: String? = null,
    val createdAt: Long = 0L,
    val sizeBytes: Long = 0L,
    val bookCount: Int = 0,
    val counts: Map<BackupCategory, Int> = emptyMap(),
    val location: String? = null,
    /** 已生成、等待交给蓝牙发送的本地文件；普通 SAF/下载导出为空。 */
    val filePath: String? = null,
    val warnings: List<String> = emptyList(),
)

/** ZIP 已经通过校验并解析出来的完整备份；临时文件由 Preparation 负责删除。 */
internal data class ParsedFullBackup(
    val archive: File,
    val manifest: FullBackupManifest,
    val shelf: ShelfBackup?,
    val stats: StatsBackup?,
    val bookmarks: BookmarksBackup?,
    val progress: ProgressBackup?,
    val settings: SettingsBackup?,
    val bookEntries: Map<String, BackupManifestFile>,
) {
    val categories: Set<BackupCategory> get() = manifest.categories.toSet()

    fun count(category: BackupCategory): Int = when (category) {
        BackupCategory.BOOKS -> shelf?.books?.size ?: 0
        BackupCategory.READING_STATS -> stats?.recordCount ?: 0
        BackupCategory.BOOKMARKS -> bookmarks?.bookmarkCount ?: 0
        BackupCategory.READING_PROGRESS -> progress?.progressCount ?: 0
        BackupCategory.SETTINGS -> settings?.count ?: 0
    }
}

/** 恢复预览；[selected] 是用户当前勾选的类别，未选中的类别不会进入事务。 */
internal data class FullRestorePreview(
    val fileName: String,
    val createdAt: Long,
    val appVersion: String,
    val formatVersion: Int,
    val availableCategories: List<BackupCategory>,
    val selectedCategories: List<BackupCategory>,
    val counts: Map<BackupCategory, Int>,
    val bookCount: Int,
    val matchedBooks: Int,
    val missingBooks: Int,
    val conflictBooks: Int,
    val bookmarkCount: Int,
    val progressCount: Int,
    val readingRecordCount: Int,
    val settingCount: Int,
    val pendingBookmarks: Int,
    val pendingProgress: Int,
    val warnings: List<String>,
)

/** 恢复计划中的书籍动作。 */
internal enum class BookRestoreAction {
    MATCHED,
    RESTORE,
    CONFLICT,
    INVALID,
}

internal data class BookRestorePlanItem(
    val entry: BackupManifestFile,
    val action: BookRestoreAction,
    val reason: String? = null,
) {
    val name: String get() = entry.bookName.orEmpty()
}

internal data class ShelfRestorePlan(
    val shelf: ShelfBackup,
    val items: List<BookRestorePlanItem>,
) {
    val restoredNames: Set<String>
        get() = items.filter {
            it.action == BookRestoreAction.MATCHED || it.action == BookRestoreAction.RESTORE
        }.mapNotNull { it.entry.bookName }.toSet()

    val haveRestoreFiles: Boolean
        get() = items.any { it.action == BookRestoreAction.RESTORE }
}

internal data class BookmarkRestorePlan(
    val backup: BookmarksBackup,
    val writes: Map<String, List<Bookmark>>,
    val pending: List<BookmarkPendingBackup>,
    val invalidItems: Int,
    val missingBooks: Int,
    val mismatchBooks: Int,
)

internal data class ProgressRestorePlan(
    val backup: ProgressBackup,
    val writes: Map<String, ReadingBackupProgress>,
    val pending: List<ReadingBackupPending>,
    val lastBookName: String?,
    val lastBookProgress: ReadingBackupProgress?,
    val readingActive: Boolean,
    val matched: Int,
    val missing: Int,
    val mismatch: Int,
    val invalid: Int,
)

internal data class StatsRestorePlan(val backup: StatsBackup)

internal data class SettingsRestorePlan(val backup: SettingsBackup)

internal data class FullRestorePlan(
    val selection: BackupSelection,
    val preview: FullRestorePreview,
    val shelfPlan: ShelfRestorePlan?,
    val statsPlan: StatsRestorePlan?,
    val bookmarksPlan: BookmarkRestorePlan?,
    val progressPlan: ProgressRestorePlan?,
    val settingsPlan: SettingsRestorePlan?,
)

internal data class FullRestorePreparation(
    val parsed: ParsedFullBackup,
    val fileName: String,
    val preview: FullRestorePreview,
) {
    fun close() {
        runCatching { parsed.archive.delete() }
    }
}

internal data class FullRestoreResult(
    val ok: Boolean,
    val message: String,
    val categories: List<BackupCategory> = emptyList(),
    val counts: Map<BackupCategory, Int> = emptyMap(),
    val restoredBooks: Int = 0,
    val restoredBookmarks: Int = 0,
    val restoredProgress: Int = 0,
    val restoredStats: Int = 0,
    val restoredSettings: Int = 0,
    val skippedConflicts: Int = 0,
    val skippedInvalid: Int = 0,
    val failedItems: Int = 0,
    val pendingBookmarks: Int = 0,
    val pendingProgress: Int = 0,
    val warnings: List<String> = emptyList(),
    val rollbackFailed: Boolean = false,
    val partial: Boolean = false,
)

/** 统一进度回调；[done]/[total] 是条目数，[bytesDone]/[bytesTotal] 是真实字节。 */
internal data class BackupProgress(
    val stage: String,
    val done: Int = 0,
    val total: Int = 0,
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val label: String = "",
) {
    val fraction: Float
        get() = when {
            bytesTotal > 0 -> (bytesDone.toDouble() / bytesTotal).toFloat().coerceIn(0f, 1f)
            total > 0 -> (done.toDouble() / total).toFloat().coerceIn(0f, 1f)
            else -> 0f
        }
}

internal typealias BackupProgressListener = (BackupProgress) -> Unit

/** 恢复入口可能拿到新版 ZIP，也可能拿到旧版 v1/v2 JSON。 */
internal sealed interface AnyRestorePreparation {
    data class Full(val preparation: FullRestorePreparation) : AnyRestorePreparation
    data class Legacy(val preparation: ReadingRestorePreparation) : AnyRestorePreparation
}

/** 导出时实际写出的临时 ZIP；由 Manager 负责复制到 SAF 后删除。 */
internal data class ExportedFullBackup(
    val file: File,
    val manifest: FullBackupManifest,
)

/** manifest 里的设置键白名单由 SettingsDataStore 决定；这里只保留常量引用。 */
internal object SettingsKeys {
    const val FONT_SIZE = ReadingPreferenceKeys.FONT_SIZE
    const val LINE_SPACING = ReadingPreferenceKeys.LINE_SPACING
    const val THEME = ReadingPreferenceKeys.THEME
    const val DPI = ReadingPreferenceKeys.DPI
    const val FONT_FACE = ReadingPreferenceKeys.FONT_FACE
    const val CLEAN_TEXT = ReadingPreferenceKeys.CLEAN_TEXT
    const val BRIGHTNESS = ReadingPreferenceKeys.BRIGHTNESS
    const val TAP_TO_PAGE = ReadingPreferenceKeys.TAP_TO_PAGE
    const val HAPTICS = ReadingPreferenceKeys.HAPTICS
    const val HAPTIC_STRENGTH = ReadingPreferenceKeys.HAPTIC_STRENGTH
    const val AUTO_SPEED = ReadingPreferenceKeys.AUTO_SPEED
    const val CROWN_SENSITIVITY = ReadingPreferenceKeys.CROWN_SENSITIVITY
    const val CROWN_REVERSED = ReadingPreferenceKeys.CROWN_REVERSED
    const val TOUCH_SENSITIVITY = ReadingPreferenceKeys.TOUCH_SENSITIVITY
    const val TXT_CHAPTER_LIMIT = ReadingPreferenceKeys.TXT_CHAPTER_LIMIT
}
