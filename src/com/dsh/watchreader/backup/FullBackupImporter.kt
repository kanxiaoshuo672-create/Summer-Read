package com.dsh.watchreader.backup

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Limits
import com.dsh.watchreader.data.preferences.ReadingStatsBackupValues

/** 本机书籍身份与章节探测；生产实现会打开书籍，JVM 测试可以注入假实现。 */
internal interface LocalBookInventory {
    fun find(name: String): LocalBookState?

    /** 章节数；无法打开时返回 null。 */
    fun chapterCount(name: String): Int?

    /** 章节正文字符数；无法读取该章时返回 null。 */
    fun chapterLength(name: String, chapter: Int): Int?
}

internal data class LocalBookState(
    val name: String,
    val format: String,
    val sizeBytes: Long,
    val sha256: String,
    val contentFingerprint: String?,
)

/**
 * 把已校验的备份与本地书籍合并成恢复计划；这里只做纯计算，不写任何数据。
 *
 * 书籍匹配使用完整 SHA-256：同名不同内容一律进入冲突，不套用旧书签/进度。
 */
internal object FullBackupImporter {
    fun previewExport(snapshot: FullBackupSnapshot): BackupContentPreview {
        val counts = LinkedHashMap<BackupCategory, Int>()
        var dataBytes = 0L
        for (category in snapshot.selection.ordered()) {
            val (count, bytes) = when (category) {
                BackupCategory.BOOKS -> (snapshot.shelf?.books?.size ?: 0) to
                    (snapshot.shelf?.let { FullBackupCodec.encodeShelf(it).toByteArray().size.toLong() } ?: 0L)
                BackupCategory.READING_STATS -> (snapshot.stats?.recordCount ?: 0) to
                    (snapshot.stats?.let { FullBackupCodec.encodeStats(it).toByteArray().size.toLong() } ?: 0L)
                BackupCategory.BOOKMARKS -> (snapshot.bookmarks?.bookmarkCount ?: 0) to
                    (snapshot.bookmarks?.let { FullBackupCodec.encodeBookmarks(it).toByteArray().size.toLong() } ?: 0L)
                BackupCategory.READING_PROGRESS -> (snapshot.progress?.progressCount ?: 0) to
                    (snapshot.progress?.let { FullBackupCodec.encodeProgress(it).toByteArray().size.toLong() } ?: 0L)
                BackupCategory.SETTINGS -> (snapshot.settings?.count ?: 0) to
                    (snapshot.settings?.let { FullBackupCodec.encodeSettings(it).toByteArray().size.toLong() } ?: 0L)
            }
            counts[category] = count
            dataBytes += bytes
        }
        val warnings = ArrayList<String>()
        if (snapshot.selection.contains(BackupCategory.BOOKS) && snapshot.books.isEmpty()) {
            warnings.add("书架没有可备份的书籍文件")
        }
        return BackupContentPreview(
            selection = snapshot.selection,
            createdAt = snapshot.createdAt,
            categories = snapshot.selection.ordered(),
            counts = counts,
            bookCount = snapshot.books.size,
            bookBytes = snapshot.totalBookBytes,
            dataBytesEstimate = dataBytes,
            warnings = warnings,
        )
    }

    fun plan(
        parsed: ParsedFullBackup,
        selection: BackupSelection,
        local: LocalBookInventory,
        now: Long = System.currentTimeMillis(),
    ): FullRestorePlan {
        if (selection.isEmpty) throw ReadingBackupException("请至少选择一个恢复类别")
        for (category in selection.categories) {
            if (category !in parsed.categories) {
                throw ReadingBackupException("备份不包含${category.title}，不能恢复该类别")
            }
        }
        val shelfPlan = if (selection.contains(BackupCategory.BOOKS)) buildShelfPlan(parsed, local) else null
        val statsPlan = if (selection.contains(BackupCategory.READING_STATS)) {
            StatsRestorePlan(parsed.stats ?: throw ReadingBackupException("备份缺少阅读时长记录"))
        } else {
            null
        }
        val progressPlan = if (selection.contains(BackupCategory.READING_PROGRESS)) {
            buildProgressPlan(parsed, local)
        } else {
            null
        }
        val bookmarksPlan = if (selection.contains(BackupCategory.BOOKMARKS)) {
            buildBookmarkPlan(parsed, local)
        } else {
            null
        }
        val settingsPlan = if (selection.contains(BackupCategory.SETTINGS)) {
            SettingsRestorePlan(parsed.settings ?: throw ReadingBackupException("备份缺少设置偏好"))
        } else {
            null
        }
        val preview = buildPreview(parsed, selection, shelfPlan, bookmarksPlan, progressPlan, statsPlan, settingsPlan)
        return FullRestorePlan(
            selection = selection,
            preview = preview,
            shelfPlan = shelfPlan,
            statsPlan = statsPlan,
            bookmarksPlan = bookmarksPlan,
            progressPlan = progressPlan,
            settingsPlan = settingsPlan,
        )
    }

    private fun buildShelfPlan(parsed: ParsedFullBackup, local: LocalBookInventory): ShelfRestorePlan {
        val shelf = parsed.shelf ?: throw ReadingBackupException("备份缺少书架数据")
        val items = ArrayList<BookRestorePlanItem>()
        for (book in shelf.books) {
            val entry = parsed.bookEntries[book.identity.name]
                ?: throw ReadingBackupException("备份缺少书籍文件：${book.identity.name}")
            val state = local.find(book.identity.name)
            val (action, reason) = when {
                state == null -> BookRestoreAction.RESTORE to null
                !state.sha256.equals(book.identity.sha256, ignoreCase = true) ->
                    BookRestoreAction.CONFLICT to "本机已有同名但内容不同的书籍"
                state.sizeBytes != book.identity.sizeBytes ->
                    BookRestoreAction.CONFLICT to "本机书籍大小不同"
                !fingerprintMatches(book.identity, state) ->
                    BookRestoreAction.CONFLICT to "本机书籍内容指纹不同"
                else -> BookRestoreAction.MATCHED to null
            }
            items.add(BookRestorePlanItem(entry, action, reason))
        }
        return ShelfRestorePlan(shelf, items)
    }

    private fun buildProgressPlan(parsed: ParsedFullBackup, local: LocalBookInventory): ProgressRestorePlan {
        val backup = parsed.progress ?: throw ReadingBackupException("备份缺少阅读进度")
        val writes = LinkedHashMap<String, ReadingBackupProgress>()
        val pending = ArrayList<ReadingBackupPending>()
        var missing = 0
        var mismatch = 0
        var invalid = 0
        for (book in backup.books) {
            val name = book.identity.name
            val state = local.find(name)
            if (state == null) {
                missing++
                pending.add(pendingOf(book, PendingReason.MISSING))
                continue
            }
            if (!state.sha256.equals(book.identity.sha256, ignoreCase = true) ||
                !fingerprintMatches(book.identity, state)
            ) {
                mismatch++
                pending.add(pendingOf(book, PendingReason.MISMATCH))
                continue
            }
            val chapterCount = local.chapterCount(name)
            if (chapterCount == null || book.progress.chapter >= chapterCount) {
                invalid++
                pending.add(pendingOf(book, PendingReason.INVALID))
                continue
            }
            val length = local.chapterLength(name, book.progress.chapter)
            if (length != null && book.progress.offset > length) {
                invalid++
                pending.add(pendingOf(book, PendingReason.INVALID))
                continue
            }
            writes[name] = book.progress
        }
        val merged = LinkedHashMap<String, ReadingBackupPending>()
        for (item in backup.pending) {
            merged.putIfAbsent(ReadingBackupValidator.pendingKey(item.name, item.sizeBytes, item.contentFingerprint), item)
        }
        for (item in pending) {
            merged[ReadingBackupValidator.pendingKey(item.name, item.sizeBytes, item.contentFingerprint)] = item
        }
        val lastBook = backup.lastBookName?.takeIf { writes.containsKey(it) }
        val lastProgress = if (lastBook != null) backup.lastBookProgress ?: writes[lastBook] else null
        return ProgressRestorePlan(
            backup = backup,
            writes = writes,
            pending = merged.values.sortedWith(compareBy({ it.name }, { it.importedAt })),
            lastBookName = lastBook,
            lastBookProgress = lastProgress,
            readingActive = backup.readingActive && lastBook != null,
            matched = writes.size,
            missing = missing,
            mismatch = mismatch,
            invalid = invalid,
        )
    }

    private fun fingerprintMatches(identity: BackupBookIdentity, state: LocalBookState): Boolean {
        val expected = identity.contentFingerprint ?: return true
        val actual = state.contentFingerprint ?: return true
        return expected.equals(actual, ignoreCase = true)
    }

    private fun pendingOf(book: ProgressBookBackup, reason: PendingReason): ReadingBackupPending =
        ReadingBackupPending(
            name = book.identity.name,
            format = book.identity.format,
            sizeBytes = book.identity.sizeBytes,
            contentFingerprint = book.identity.contentFingerprint,
            progress = book.progress,
            reason = reason,
            backupId = null,
            importedAt = System.currentTimeMillis(),
        )

    private fun buildBookmarkPlan(parsed: ParsedFullBackup, local: LocalBookInventory): BookmarkRestorePlan {
        val backup = parsed.bookmarks ?: throw ReadingBackupException("备份缺少书签数据")
        val writes = LinkedHashMap<String, List<Bookmark>>()
        val pending = LinkedHashMap<String, BookmarkPendingBackup>()
        var invalidItems = 0
        var missing = 0
        var mismatch = 0
        for (book in backup.books) {
            val name = book.identity.name
            val state = local.find(name)
            if (state == null) {
                missing++
                pending[name] = BookmarkPendingBackup(book.identity, PendingReason.MISSING, book.bookmarks, null, 0L)
                continue
            }
            if (!state.sha256.equals(book.identity.sha256, ignoreCase = true) ||
                !fingerprintMatches(book.identity, state)
            ) {
                mismatch++
                pending[name] = BookmarkPendingBackup(book.identity, PendingReason.MISMATCH, book.bookmarks, null, 0L)
                continue
            }
            val chapterCount = local.chapterCount(name)
            if (chapterCount == null) {
                invalidItems += book.bookmarks.size
                pending[name] = BookmarkPendingBackup(book.identity, PendingReason.INVALID, book.bookmarks, null, 0L)
                continue
            }
            val valid = ArrayList<Bookmark>(book.bookmarks.size)
            for (bookmark in book.bookmarks) {
                if (valid.size >= Limits.MAX_BOOKMARKS) break
                if (bookmark.chapter >= chapterCount) {
                    invalidItems++
                    continue
                }
                val length = local.chapterLength(name, bookmark.chapter)
                if (length != null && bookmark.offset > length) {
                    invalidItems++
                    continue
                }
                valid.add(bookmark)
            }
            if (valid.isNotEmpty()) writes[name] = valid
        }
        for (item in backup.pending) {
            pending.putIfAbsent(item.identity.name, item)
        }
        return BookmarkRestorePlan(
            backup = backup,
            writes = writes,
            pending = pending.values.toList(),
            invalidItems = invalidItems,
            missingBooks = missing,
            mismatchBooks = mismatch,
        )
    }

    private fun buildPreview(
        parsed: ParsedFullBackup,
        selection: BackupSelection,
        shelf: ShelfRestorePlan?,
        bookmarks: BookmarkRestorePlan?,
        progress: ProgressRestorePlan?,
        stats: StatsRestorePlan?,
        settings: SettingsRestorePlan?,
    ): FullRestorePreview {
        val counts = LinkedHashMap<BackupCategory, Int>()
        for (category in parsed.manifest.categories) counts[category] = parsed.count(category)
        val matched = shelf?.items?.count { it.action == BookRestoreAction.MATCHED } ?: 0
        val missing = shelf?.items?.count { it.action == BookRestoreAction.RESTORE } ?: 0
        val conflicts = shelf?.items?.count { it.action == BookRestoreAction.CONFLICT } ?: 0
        val warnings = ArrayList<String>()
        if (missing > 0) warnings.add("$missing 本书籍文件本机不存在，将恢复到书籍目录")
        if (conflicts > 0) warnings.add("$conflicts 本同名书籍内容不同，将保留本机文件，不静默覆盖")
        if (bookmarks != null) {
            if (bookmarks.missingBooks > 0) warnings.add("${bookmarks.missingBooks} 本书缺失，书签保留在待匹配区")
            if (bookmarks.mismatchBooks > 0) warnings.add("${bookmarks.mismatchBooks} 本书内容不匹配，书签不会套用")
            if (bookmarks.invalidItems > 0) warnings.add("${bookmarks.invalidItems} 个书签章节/偏移越界，已跳过")
        }
        if (progress != null && progress.missing + progress.mismatch + progress.invalid > 0) {
            warnings.add("${progress.missing + progress.mismatch + progress.invalid} 本书进度进入待匹配，不套用旧位置")
        }
        if (selection.contains(BackupCategory.SETTINGS)) {
            warnings.add("恢复设置会替换本机阅读偏好；未选中的类别不会改动")
        }
        if (selection.contains(BackupCategory.READING_STATS)) {
            warnings.add("恢复阅读时长会整体替换本机统计；阅读进度不会因此改变")
        }
        if (selection.contains(BackupCategory.READING_PROGRESS)) {
            warnings.add("恢复阅读进度会整体替换本机进度；阅读时长不会因此改变")
        }
        if (selection.contains(BackupCategory.BOOKMARKS)) {
            warnings.add("恢复书签会整体替换本机书签；其他类别不会改变")
        }
        if (selection.contains(BackupCategory.BOOKS)) {
            warnings.add("书架置顶/顺序/合集会按备份替换，本地独有书籍文件保留")
        }
        return FullRestorePreview(
            fileName = parsed.archive.name,
            createdAt = parsed.manifest.createdAt,
            appVersion = parsed.manifest.appVersion,
            formatVersion = parsed.manifest.formatVersion,
            availableCategories = parsed.manifest.categories,
            selectedCategories = selection.ordered(),
            counts = counts,
            bookCount = shelf?.shelf?.books?.size ?: (counts[BackupCategory.BOOKS] ?: 0),
            matchedBooks = matched,
            missingBooks = missing,
            conflictBooks = conflicts,
            bookmarkCount = bookmarks?.let { it.writes.values.sumOf { list -> list.size } + it.pending.sumOf { p -> p.bookmarks.size } }
                ?: (counts[BackupCategory.BOOKMARKS] ?: 0),
            progressCount = progress?.writes?.size ?: (counts[BackupCategory.READING_PROGRESS] ?: 0),
            readingRecordCount = stats?.backup?.recordCount ?: (counts[BackupCategory.READING_STATS] ?: 0),
            settingCount = settings?.backup?.count ?: (counts[BackupCategory.SETTINGS] ?: 0),
            pendingBookmarks = bookmarks?.pending?.sumOf { it.bookmarks.size } ?: 0,
            pendingProgress = progress?.pending?.size ?: 0,
            warnings = warnings,
        )
    }
}
