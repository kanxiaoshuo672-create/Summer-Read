package com.dsh.watchreader.backup

import org.json.JSONObject
import java.time.ZoneId

/**
 * 全量备份 JSON 编解码门面。
 *
 * 职责已经按数据类别拆开：
 * - [BackupJson]：不可信 JSON 的字段/日期/路径/书名校验原语；
 * - [FullBackupManifestCodec]：清单、文件条目与格式版本兼容；
 * - [FullBackupShelfCodec] / [FullBackupStatsCodec] / [FullBackupBookmarksCodec] /
 *   [FullBackupProgressCodec] / [FullBackupSettingsCodec]：各数据类别；
 * - [BackupIdentityCodec]：书籍身份（书架、书签、进度共用）。
 *
 * 本对象保留原有公开入口，调用方与旧版行为不变；新增字段应落到对应类别文件，
 * 不要继续堆在这里。
 */
internal object FullBackupCodec {
    fun encodeManifest(manifest: FullBackupManifest): String =
        FullBackupManifestCodec.encodeManifest(manifest)

    fun parseManifest(text: String, nowMs: Long = System.currentTimeMillis()): FullBackupManifest =
        FullBackupManifestCodec.parseManifest(text, nowMs)

    fun encodeShelf(shelf: ShelfBackup): String = FullBackupShelfCodec.encodeShelf(shelf)

    fun parseShelf(text: String): ShelfBackup = FullBackupShelfCodec.parseShelf(text)

    fun encodeStats(stats: StatsBackup): String = FullBackupStatsCodec.encodeStats(stats)

    fun parseStats(
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): StatsBackup = FullBackupStatsCodec.parseStats(text, nowMs, zone)

    fun encodeBookmarks(bookmarks: BookmarksBackup): String =
        FullBackupBookmarksCodec.encodeBookmarks(bookmarks)

    fun parseBookmarks(text: String): BookmarksBackup = FullBackupBookmarksCodec.parseBookmarks(text)

    fun encodeBookmarkPending(list: List<BookmarkPendingBackup>): String =
        FullBackupBookmarksCodec.encodeBookmarkPending(list)

    fun encodeProgress(progress: ProgressBackup): String =
        FullBackupProgressCodec.encodeProgress(progress)

    fun parseProgress(text: String, nowMs: Long = System.currentTimeMillis()): ProgressBackup =
        FullBackupProgressCodec.parseProgress(text, nowMs)

    fun encodeSettings(settings: SettingsBackup): String =
        FullBackupSettingsCodec.encodeSettings(settings)

    fun parseSettings(text: String): SettingsBackup = FullBackupSettingsCodec.parseSettings(text)

    fun encodeIdentity(identity: BackupBookIdentity): JSONObject =
        BackupIdentityCodec.encodeIdentity(identity)

    fun parseIdentity(
        item: JSONObject,
        label: String,
        allowEmptySha: Boolean = false,
    ): BackupBookIdentity = BackupIdentityCodec.parseIdentity(item, label, allowEmptySha)

    fun validateBookName(raw: String, label: String) = BackupJson.validateBookName(raw, label)

    fun negotiateFormat(raw: String): String = BackupJson.negotiateFormat(raw)

    fun safePath(path: String): Boolean = BackupJson.safePath(path)
}
