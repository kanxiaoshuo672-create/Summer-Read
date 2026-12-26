package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.preferences.SettingsDataStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 备份的一致性快照。
 *
 * 调用方已经 checkpoint 并结算完当前阅读会话；这里只读一次 reader 文件快照和
 * 一次书架视图快照，再从同一份内存副本解析五个类别。书籍文件在快照中记录
 * 大小/修改时间/SHA-256，导出前还会再次核对，防止备份到一半被替换。
 */
internal class BackupSnapshotCoordinator(
    private val reader: ReadingKeyValueStore,
    private val shelfView: ReadingKeyValueStore,
    private val files: BookFileAccess,
    private val settings: SettingsDataStore,
) {
    fun snapshot(
        selection: BackupSelection,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        onProgress: BackupProgressListener? = null,
    ): FullBackupSnapshot {
        if (selection.isEmpty) throw ReadingBackupException("请至少选择一个备份类别")
        val readerPrefs = reader.snapshot()
        val shelfPrefs = shelfView.snapshot()
        val stamp = Instant.ofEpochMilli(now).atZone(zone)
        val createdAtText = stamp.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US))
        val names = LinkedHashSet<String>()
        if (selection.contains(BackupCategory.BOOKS)) {
            names.addAll(files.bookFiles().map { it.name })
        }
        if (selection.contains(BackupCategory.BOOKMARKS)) {
            names.addAll(BackupSnapshotBuilders.bookmarkNames(readerPrefs))
        }
        if (selection.contains(BackupCategory.READING_PROGRESS)) {
            names.addAll(BackupSnapshotBuilders.progressNames(readerPrefs))
        }
        val identities = hashBooks(names, readerPrefs, now, onProgress)
        val allFiles = if (selection.contains(BackupCategory.BOOKS)) files.bookFiles() else emptyList()
        val bookFiles = allFiles.mapNotNull { file ->
            val identity = identities[file.name] ?: return@mapNotNull null
            BackupBookFile(
                name = file.name,
                format = identity.format,
                file = file,
                sizeBytes = identity.sizeBytes,
                modifiedAt = file.lastModified(),
                sha256 = identity.sha256,
                contentFingerprint = identity.contentFingerprint,
            )
        }.sortedBy { it.name }

        val shelf = if (selection.contains(BackupCategory.BOOKS)) {
            BackupSnapshotBuilders.buildShelf(bookFiles, readerPrefs, shelfPrefs)
        } else {
            null
        }
        val stats = if (selection.contains(BackupCategory.READING_STATS)) {
            BackupSnapshotBuilders.buildStats(readerPrefs, now, zone)
        } else {
            null
        }
        val bookmarks = if (selection.contains(BackupCategory.BOOKMARKS)) {
            BackupSnapshotBuilders.buildBookmarks(readerPrefs, identities, now)
        } else {
            null
        }
        val progress = if (selection.contains(BackupCategory.READING_PROGRESS)) {
            BackupSnapshotBuilders.buildProgress(readerPrefs, identities, now)
        } else {
            null
        }
        val settingsBackup = if (selection.contains(BackupCategory.SETTINGS)) {
            val values = settings.backupValues(readerPrefs)
            SettingsBackup(values.map { (key, value) ->
                when (value) {
                    is Int -> SettingBackupEntry(key, "int", value)
                    is Long -> SettingBackupEntry(key, "long", value)
                    is Boolean -> SettingBackupEntry(key, "bool", value)
                    else -> SettingBackupEntry(key, "string", value.toString())
                }
            })
        } else {
            null
        }
        return FullBackupSnapshot(
            selection = selection,
            createdAt = now,
            createdAtText = createdAtText,
            timeZone = zone.id,
            readerPrefs = readerPrefs,
            shelfViewPrefs = shelfPrefs,
            shelf = shelf,
            stats = stats,
            bookmarks = bookmarks,
            progress = progress,
            settings = settingsBackup,
            books = bookFiles,
        )
    }

    private fun hashBooks(
        names: Collection<String>,
        prefs: Map<String, Any?>,
        now: Long,
        onProgress: BackupProgressListener?,
    ): Map<String, BackupBookIdentity> {
        val targets = names.mapNotNull { name -> files.bookFile(name)?.let { name to it } }.sortedBy { it.first }
        val totalBytes = targets.sumOf { it.second.length() }
        var doneBytes = 0L
        val result = LinkedHashMap<String, BackupBookIdentity>()
        for ((index, pair) in targets.withIndex()) {
            val (name, file) = pair
            val beforeSize = file.length()
            val beforeModified = file.lastModified()
            onProgress?.invoke(
                BackupProgress(
                    stage = "校验书籍",
                    done = index,
                    total = targets.size,
                    bytesDone = doneBytes,
                    bytesTotal = totalBytes,
                    label = name,
                ),
            )
            val sha = BookDigest.sha256(file) { read ->
                onProgress?.invoke(
                    BackupProgress(
                        stage = "校验书籍",
                        done = index,
                        total = targets.size,
                        bytesDone = doneBytes + read,
                        bytesTotal = totalBytes,
                        label = name,
                    ),
                )
            }
            if (file.length() != beforeSize || file.lastModified() != beforeModified) {
                throw ReadingBackupException("书籍文件在备份过程中发生变化：$name")
            }
            doneBytes += beforeSize
            result[name] = BackupBookIdentity(
                name = name,
                format = bookFormatOf(name),
                sizeBytes = beforeSize,
                sha256 = sha,
                contentFingerprint = BookFingerprint.of(file),
            )
            onProgress?.invoke(
                BackupProgress(
                    stage = "校验书籍",
                    done = index + 1,
                    total = targets.size,
                    bytesDone = doneBytes,
                    bytesTotal = totalBytes,
                    label = name,
                ),
            )
        }
        return result
    }
}
