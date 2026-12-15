package com.dsh.watchreader.backup

import com.dsh.watchreader.data.preferences.ReadingCollection

/** 统一阅读数据备份的版本与格式常量。 */
internal object ReadingBackupFormat {
    const val LEGACY = 1
    const val CURRENT = 2
    const val APP_NAME = "Summer Read"
    const val FINGERPRINT_ALGORITHM = "sha256-head-tail-64k-v1"
    const val PENDING_KEY = "backup.pending.v1"
}

internal data class ReadingBackupDay(
    val date: String,
    val seconds: Int,
)

internal data class ReadingBackupProgress(
    val chapter: Int,
    val offset: Int,
    val percent: Int,
    val chapterTitle: String,
    val lastReadAt: Long,
)

/** 某天某本书的明细：秒数和当天新增百分点，用于恢复阅读记录页的速度统计。 */
internal data class ReadingBackupDayBook(
    val date: String,
    val name: String,
    val seconds: Int,
    val progress: Int,
    val bookId: String? = null,
)

internal data class ReadingBackupBook(
    val name: String,
    val format: String?,
    val sizeBytes: Long?,
    val contentFingerprint: String?,
    val seconds: Int,
    val progress: ReadingBackupProgress?,
    val bookId: String? = null,
)

internal data class ReadingBackupLastBook(
    val name: String,
    val progress: ReadingBackupProgress?,
)

internal enum class PendingReason {
    MISSING,
    MISMATCH,
    INVALID;

    fun wireName(): String = when (this) {
        MISSING -> "missing"
        MISMATCH -> "mismatch"
        INVALID -> "invalid"
    }
}

internal data class ReadingBackupPending(
    val name: String,
    val format: String?,
    val sizeBytes: Long?,
    val contentFingerprint: String?,
    val progress: ReadingBackupProgress,
    val reason: PendingReason,
    val backupId: String?,
    val importedAt: Long,
)

/** 完整备份的内存模型；v1 只有 duration 相关字段。 */
internal data class ReadingBackup(
    val format: Int,
    val backupId: String?,
    val exportedAt: Long,
    val exportedAtText: String?,
    val timeZone: String?,
    val totalSeconds: Int,
    val days: List<ReadingBackupDay>,
    val books: List<ReadingBackupBook>,
    val lastBook: ReadingBackupLastBook?,
    val pending: List<ReadingBackupPending>,
    /** 手动合集；null = 旧备份没有该字段，恢复时保留本机合集。 */
    val collections: List<ReadingCollection>? = null,
    /** 每日 × 单书明细；null/空 = 旧备份没有明细，只恢复聚合数据。 */
    val dayBooks: List<ReadingBackupDayBook> = emptyList(),
) {
    val isLegacy: Boolean get() = format == ReadingBackupFormat.LEGACY
}

/** 本地书籍的身份信息，用于恢复匹配；不存在时 map 中不出现。 */
internal data class LocalBookInfo(
    val name: String,
    val format: String,
    val sizeBytes: Long,
    val fingerprint: String?,
    val chapterCount: Int?,
)

/** 本机阅读数据快照。 */
internal data class LocalReadingSnapshot(
    val days: Map<String, Int>,
    val books: Map<String, LocalBookSnapshot>,
    val totalSeconds: Int,
    val lastBookName: String?,
    val readingActive: Boolean,
    val pending: List<ReadingBackupPending>,
    val collections: List<ReadingCollection> = emptyList(),
    val dayBooks: List<ReadingBackupDayBook> = emptyList(),
    /** 按 bookId 排列的统计书籍；同名书籍不会被 Map 键合并。 */
    val bookList: List<LocalBookSnapshot> = emptyList(),
)

internal data class LocalBookSnapshot(
    val name: String,
    val progress: ReadingBackupProgress?,
    val seconds: Int,
    val bookId: String? = null,
)

internal sealed interface BookMatch {
    data class Matched(val name: String) : BookMatch
    data class Missing(val name: String) : BookMatch
    data class Mismatch(val name: String, val reason: String) : BookMatch
    data class Invalid(val name: String, val reason: String) : BookMatch
}

internal data class ReadingRestorePlan(
    val format: Int,
    val backupId: String?,
    val days: List<ReadingBackupDay>,
    val books: List<ReadingBackupBook>,
    val totalSeconds: Int,
    val progressWrites: List<ReadingBackupBook>,
    val pending: List<ReadingBackupPending>,
    val lastBook: ReadingBackupLastBook?,
    val readingActive: Boolean,
    val replaceProgress: Boolean,
    val replaceLastBook: Boolean,
    val matches: List<BookMatch>,
    val localOnly: List<String>,
    val preview: ReadingBackupPreview,
    /** null = 不改动本机手动合集；空列表 = 清空。 */
    val collections: List<ReadingCollection>? = null,
    val dayBooks: List<ReadingBackupDayBook> = emptyList(),
) {
    val isLegacy: Boolean get() = format == ReadingBackupFormat.LEGACY
}

/** 恢复前预览，供确认页展示。 */
internal data class ReadingBackupPreview(
    val format: Int,
    val backupId: String?,
    val exportedAt: Long,
    val totalSeconds: Int,
    val dayCount: Int,
    val bookCount: Int,
    val progressCount: Int,
    val lastBookName: String?,
    val matched: Int = 0,
    val missing: Int = 0,
    val mismatch: Int = 0,
    val localOnly: Int = 0,
    val pendingCount: Int = 0,
    val warnings: List<String> = emptyList(),
    val dayBookCount: Int = 0,
) {
    val isLegacy: Boolean get() = format == ReadingBackupFormat.LEGACY
}

/** 已解析、已预演但尚未写入的恢复数据。 */
internal data class ReadingRestorePreparation(
    val backup: ReadingBackup,
    val preview: ReadingBackupPreview,
)

data class ReadingRestoreResult(
    val ok: Boolean,
    val message: String,
    val legacy: Boolean = false,
    val matched: Int = 0,
    val missing: Int = 0,
    val mismatch: Int = 0,
    val pending: Int = 0,
    val books: Int = 0,
    val days: Int = 0,
    /** 恢复失败后，回滚是否也未能确认；为 true 时不能向用户声称“数据保持原样”。 */
    val rollbackFailed: Boolean = false,
)

/** 解析/校验/读取失败时抛出，message 直接给用户看。 */
internal class ReadingBackupException(message: String) : Exception(message)
