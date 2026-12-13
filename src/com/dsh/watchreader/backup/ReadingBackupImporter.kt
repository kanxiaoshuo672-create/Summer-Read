package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits

/**
 * 把已解析的备份与本地书籍/本地 pending 合并成可执行的恢复计划。
 *
 * 这里不做任何 I/O。v1 只生成时长恢复计划；v2 生成完整计划，并把无法匹配的
 * 进度放入 pending，绝不把章节/偏移套到另一份文件上。
 */
internal object ReadingBackupImporter {
    fun plan(
        backup: ReadingBackup,
        localBooks: Map<String, LocalBookInfo>,
        localNames: Set<String>,
        existingPending: List<ReadingBackupPending>,
        importedAt: Long,
    ): ReadingRestorePlan {
        if (backup.isLegacy) {
            val preview = ReadingBackupPreview(
                format = backup.format,
                backupId = null,
                exportedAt = backup.exportedAt,
                totalSeconds = backup.totalSeconds,
                dayCount = backup.days.size,
                bookCount = backup.books.size,
                progressCount = 0,
                lastBookName = null,
                pendingCount = existingPending.size,
                warnings = listOf("旧版备份只恢复阅读时长，本机阅读进度不会改动"),
                dayBookCount = 0,
            )
            return ReadingRestorePlan(
                format = backup.format,
                backupId = null,
                days = backup.days,
                books = backup.books,
                totalSeconds = backup.totalSeconds,
                progressWrites = emptyList(),
                pending = existingPending,
                lastBook = null,
                readingActive = false,
                replaceProgress = false,
                replaceLastBook = false,
                matches = emptyList(),
                localOnly = emptyList(),
                preview = preview,
                collections = null,
                dayBooks = emptyList(),
            )
        }

        val matches = ArrayList<BookMatch>(backup.books.size)
        val progressWrites = ArrayList<ReadingBackupBook>()
        val incomingPending = ArrayList<ReadingBackupPending>()
        val matchedKeys = HashSet<String>()
        for (book in backup.books) {
            val local = localBooks[book.name]
            val match = matchBook(book, local)
            matches.add(match)
            when (match) {
                is BookMatch.Matched -> {
                    matchedKeys.add(ReadingBackupValidator.pendingKey(book.name, book.sizeBytes, book.contentFingerprint))
                    if (book.progress != null) progressWrites.add(book)
                }
                is BookMatch.Missing -> {
                    if (book.progress != null) incomingPending.add(pending(book, PendingReason.MISSING, backup.backupId, importedAt))
                }
                is BookMatch.Mismatch -> {
                    if (book.progress != null) incomingPending.add(pending(book, PendingReason.MISMATCH, backup.backupId, importedAt))
                }
                is BookMatch.Invalid -> {
                    if (book.progress != null) incomingPending.add(pending(book, PendingReason.INVALID, backup.backupId, importedAt))
                }
            }
        }

        val pending = mergePending(existingPending, incomingPending, matchedKeys)

        val localOnly = localNames.filterNot { name -> backup.books.any { it.name == name } }.sorted()
        val lastBook = backup.lastBook
        val readingActive = lastBook != null && localBooks.containsKey(lastBook.name)
        val matched = matches.count { it is BookMatch.Matched }
        val missing = matches.count { it is BookMatch.Missing }
        val mismatch = matches.count { it is BookMatch.Mismatch }
        val invalid = matches.count { it is BookMatch.Invalid }

        val warnings = ArrayList<String>()
        if (missing > 0) warnings.add("$missing 本书在本机不存在，进度会保留在待恢复区")
        if (mismatch + invalid > 0) warnings.add("${mismatch + invalid} 本书内容不匹配，不会套用旧进度")
        if (localOnly.isNotEmpty()) warnings.add("恢复会清除本机 ${localOnly.size} 本独有书籍的进度")
        if (pending.isNotEmpty()) warnings.add("本机已有/新增 ${pending.size} 本待恢复进度")

        val preview = ReadingBackupPreview(
            format = backup.format,
            backupId = backup.backupId,
            exportedAt = backup.exportedAt,
            totalSeconds = backup.totalSeconds,
            dayCount = backup.days.size,
            bookCount = backup.books.size,
            progressCount = backup.books.count { it.progress != null },
            lastBookName = lastBook?.name,
            matched = matched,
            missing = missing,
            mismatch = mismatch + invalid,
            localOnly = localOnly.size,
            pendingCount = pending.size,
            warnings = warnings,
            dayBookCount = backup.dayBooks.size,
        )

        return ReadingRestorePlan(
            format = backup.format,
            backupId = backup.backupId,
            days = backup.days,
            books = backup.books,
            totalSeconds = backup.totalSeconds,
            progressWrites = progressWrites,
            pending = pending,
            lastBook = lastBook,
            readingActive = readingActive,
            replaceProgress = true,
            replaceLastBook = true,
            matches = matches,
            localOnly = localOnly,
            preview = preview,
            collections = backup.collections,
            dayBooks = backup.dayBooks,
        )
    }

    fun previewForExport(backup: ReadingBackup): ReadingBackupPreview = ReadingBackupPreview(
        format = backup.format,
        backupId = backup.backupId,
        exportedAt = backup.exportedAt,
        totalSeconds = backup.totalSeconds,
        dayCount = backup.days.size,
        bookCount = backup.books.size,
        progressCount = backup.books.count { it.progress != null },
        lastBookName = backup.lastBook?.name,
        pendingCount = backup.pending.size,
        dayBookCount = backup.dayBooks.size,
    )

    private fun matchBook(book: ReadingBackupBook, local: LocalBookInfo?): BookMatch {
        if (local == null) return BookMatch.Missing(book.name)
        if (book.format != null && !book.format.equals(local.format, ignoreCase = true)) {
            return BookMatch.Mismatch(book.name, "文件格式不一致")
        }
        if (book.sizeBytes != null && book.sizeBytes != local.sizeBytes) {
            return BookMatch.Mismatch(book.name, "文件大小不一致")
        }
        if (book.contentFingerprint != null && local.fingerprint != null &&
            !book.contentFingerprint.equals(local.fingerprint, ignoreCase = true)
        ) {
            return BookMatch.Mismatch(book.name, "文件内容指纹不一致")
        }
        val progress = book.progress
        if (progress != null && local.chapterCount != null && progress.chapter >= local.chapterCount) {
            return BookMatch.Invalid(book.name, "章节超出当前书籍范围")
        }
        return BookMatch.Matched(book.name)
    }

    private fun pending(
        book: ReadingBackupBook,
        reason: PendingReason,
        backupId: String?,
        importedAt: Long,
    ): ReadingBackupPending = ReadingBackupPending(
        name = book.name,
        format = book.format,
        sizeBytes = book.sizeBytes,
        contentFingerprint = book.contentFingerprint,
        progress = checkNotNull(book.progress),
        reason = reason,
        backupId = backupId,
        importedAt = importedAt,
    )

    private fun mergePending(
        existing: List<ReadingBackupPending>,
        incoming: List<ReadingBackupPending>,
        matchedKeys: Set<String>,
    ): List<ReadingBackupPending> {
        val byKey = LinkedHashMap<String, ReadingBackupPending>()
        for (item in existing) {
            val key = ReadingBackupValidator.pendingKey(item.name, item.sizeBytes, item.contentFingerprint)
            if (key !in matchedKeys) byKey[key] = item
        }
        for (item in incoming) {
            val key = ReadingBackupValidator.pendingKey(item.name, item.sizeBytes, item.contentFingerprint)
            val old = byKey[key]
            if (old == null || newer(item, old)) byKey[key] = item
        }
        if (byKey.size > Limits.MAX_READING_PENDING) {
            throw ReadingBackupException("待恢复进度记录过多，无法安全合并")
        }
        return byKey.values.sortedWith(compareBy({ it.name }, { it.sizeBytes ?: -1L }, { it.contentFingerprint.orEmpty() }))
    }

    private fun newer(a: ReadingBackupPending, b: ReadingBackupPending): Boolean {
        val aTime = maxOf(a.progress.lastReadAt, a.importedAt)
        val bTime = maxOf(b.progress.lastReadAt, b.importedAt)
        return aTime >= bTime
    }
}
