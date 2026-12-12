package com.dsh.watchreader.backup

import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Limits
import com.dsh.watchreader.data.BookFileCoordinator
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.DayBookReading
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.preferences.ReadingProgressStore
import com.dsh.watchreader.data.preferences.ReadingStatsBackupValues
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.reading.ReadingSessionRegistry
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

/** 生产环境的本地书籍探测：完整 SHA-256 + 按需打开书籍校验章节。 */
internal class BookFilesInventory(private val files: BookFileAccess) : LocalBookInventory, Closeable {
    private data class CachedState(val size: Long, val modified: Long, val state: LocalBookState)

    private val states = HashMap<String, CachedState?>()
    private val chapterCounts = HashMap<String, Int?>()
    private val opened = HashMap<String, Book>()

    override fun find(name: String): LocalBookState? {
        val file = files.bookFile(name) ?: return null
        val size = file.length()
        val modified = file.lastModified()
        val cached = states[name]
        if (cached != null && cached.size == size && cached.modified == modified) return cached.state
        val state = LocalBookState(
            name = name,
            format = bookFormatOf(name),
            sizeBytes = size,
            sha256 = BookDigest.sha256(file),
            contentFingerprint = BookFingerprint.of(file),
        )
        states[name] = CachedState(size, modified, state)
        return state
    }

    override fun chapterCount(name: String): Int? {
        if (chapterCounts.containsKey(name)) return chapterCounts[name]
        val result = try {
            open(name)?.chapterCount()
        } catch (_: Exception) {
            null
        }
        chapterCounts[name] = result
        return result
    }

    override fun chapterLength(name: String, chapter: Int): Int? = try {
        val book = open(name) ?: return null
        if (chapter < 0 || chapter >= book.chapterCount()) null else book.chapter(chapter).chars
    } catch (_: Exception) {
        null
    }

    private fun open(name: String): Book? {
        opened[name]?.let { return it }
        val file = files.bookFile(name) ?: return null
        return try {
            ReadingEngine.open(file).also { opened[name] = it }
        } catch (_: Exception) {
            null
        }
    }

    override fun close() {
        for (book in opened.values) runCatching { book.close() }
        opened.clear()
    }
}

/**
 * 五类数据的恢复事务。
 *
 * 在写入任何用户数据之前先做空间/可写性预检，再把 reader 与书架视图快照、
 * 计划新增书籍和临时文件记录写入 [RestoreJournalStore]。之后每进入一个阶段、
 * 每发布一本书、每完成一个类别都推进日志。任何异常都尝试用持久化快照和内容
 * 哈希做幂等回滚；回滚失败时保留日志与快照，标记 FAILED_RECOVERY_REQUIRED。
 *
 * 最终统计只使用书籍落盘后重新生成的 effectivePlan，不混用预览时的原始 plan。
 */
internal class FullBackupTransaction(
    private val reader: ReadingKeyValueStore,
    private val shelfView: ReadingKeyValueStore,
    private val files: BookFileAccess,
    private val stores: ReaderStores,
    private val shelfPreferences: ShelfPreferences,
    private val journalStore: RestoreJournalStore,
    private val onSettingsRestored: () -> Unit = {},
    private val storageProbe: RestoreStorageProbe = AndroidRestoreStorageProbe,
) {
    fun execute(
        parsed: ParsedFullBackup,
        plan: FullRestorePlan,
        onProgress: BackupProgressListener? = null,
    ): FullRestoreResult {
        if (ReadingSessionRegistry.hasOpenReader()) {
            return failure("请先退回书架（退出阅读器），再恢复数据", plan)
        }
        val selection = plan.selection
        if (selection.isEmpty) return failure("请至少选择一个恢复类别", plan)
        for (category in selection.categories) {
            if (category !in parsed.categories) {
                return failure("备份不包含${category.title}，不能恢复该类别", plan)
            }
        }

        val beforeReader = reader.snapshot()
        val beforeShelfView = shelfView.snapshot()
        val plannedBooks = RestoreJournalStore.plannedBooks(plan)
        val snapshotBytes = try {
            ReadingSnapshotCodec.encode(beforeReader).toByteArray(Charsets.UTF_8).size.toLong() +
                ReadingSnapshotCodec.encode(beforeShelfView).toByteArray(Charsets.UTF_8).size.toLong()
        } catch (error: Exception) {
            return failure("无法保存恢复前快照：${error.message ?: "数据格式异常"}", plan)
        }
        val bookBytes = saturatedSum(plannedBooks.map { it.sizeBytes })
        val space = RestorePreflight.check(
            bookDirectory = files.bookDirectory(),
            journalDirectory = journalStore.rootDirectory,
            bookBytes = bookBytes,
            snapshotBytes = snapshotBytes,
            probe = storageProbe,
        )
        if (!space.ok) return failure(space.message, plan)

        val journal = try {
            journalStore.begin(
                backupId = parsed.manifest.backupId,
                selection = selection,
                readerSnapshot = beforeReader,
                shelfSnapshot = beforeShelfView,
                plannedBooks = plannedBooks,
            )
        } catch (error: Exception) {
            return failure("无法创建恢复事务日志，尚未修改数据：${error.message ?: "写入失败"}", plan)
        }

        val warnings = ArrayList<String>(plan.preview.warnings)
        var runtimeConflicts = 0
        var runtimeConflictNames = emptySet<String>()
        var publishedBooks = 0
        var effectivePlan = plan
        var currentJournal = journal
        try {
            currentJournal = journalStore.update(currentJournal.copy(phase = RestorePhase.RESTORING_BOOKS))
            if (plan.shelfPlan != null) {
                val outcome = restoreBookFiles(
                    parsed = parsed,
                    plan = plan.shelfPlan,
                    journal = currentJournal,
                    onProgress = onProgress,
                ) { next ->
                    currentJournal = journalStore.update(next)
                    currentJournal
                }
                currentJournal = outcome.journal
                publishedBooks = outcome.published
                runtimeConflicts = outcome.conflicts
                runtimeConflictNames = outcome.conflictNames
                if (runtimeConflicts > 0) {
                    warnings.add("$runtimeConflicts 本书在恢复过程中出现同名不同内容，已保留本机文件")
                }
                currentJournal = journalStore.update(
                    currentJournal.copy(
                        completedCategories = (currentJournal.completedCategories + BackupCategory.BOOKS).distinct(),
                    ),
                )
            }

            // 书籍文件落盘后重新生成书签/进度计划：同一事务里刚恢复的书现在可以
            // 打开，必须重新校验章节和偏移，而不是沿用“缺失书籍”的 pending 结论。
            effectivePlan = if (plan.shelfPlan != null &&
                (plan.bookmarksPlan != null || plan.progressPlan != null)
            ) {
                BookFilesInventory(files).use { inventory ->
                    FullBackupImporter.plan(parsed, plan.selection, inventory)
                }
            } else {
                plan
            }

            currentJournal = journalStore.update(currentJournal.copy(phase = RestorePhase.RESTORING_DATA))
            writePreferences(effectivePlan, runtimeConflictNames, warnings, onProgress) { category ->
                currentJournal = journalStore.update(
                    currentJournal.copy(
                        completedCategories = (currentJournal.completedCategories + category).distinct(),
                    ),
                )
            }

            // 写入完成后记录精确的 reader/shelf 摘要。进程在验证/提交阶段被杀时，
            // 启动恢复只有摘要完全一致才继续提交，否则回滚到事务前快照。
            val expectedReader = journalStore.digest(reader.snapshot())
            val expectedShelf = journalStore.digest(shelfView.snapshot())
            currentJournal = journalStore.update(
                currentJournal.copy(
                    phase = RestorePhase.VERIFYING,
                    expectedReaderDigest = expectedReader,
                    expectedShelfDigest = expectedShelf,
                ),
            )
            verify(effectivePlan, runtimeConflictNames, warnings)
            onSettingsRestored()
            currentJournal = journalStore.update(currentJournal.copy(phase = RestorePhase.COMMITTING))
            val result = successResult(
                plan = effectivePlan,
                selection = selection,
                publishedBooks = publishedBooks,
                runtimeConflicts = runtimeConflicts,
                warnings = warnings,
            )
            journalStore.markCompleted(currentJournal)
            runCatching { journalStore.delete(currentJournal) }
            return result
        } catch (error: Exception) {
            val reason = error.message ?: "恢复失败"
            val recovery = RestoreJournalRecovery.rollback(
                store = journalStore,
                reader = reader,
                shelfView = shelfView,
                files = files,
                journal = currentJournal,
                onDataRestored = onSettingsRestored,
            )
            val rollbackFailed = !recovery.success
            val base = if (rollbackFailed) {
                "恢复失败，且回滚未完全确认；已保留恢复日志和快照。原因：$reason"
            } else {
                "恢复失败，本机数据已回滚。原因：$reason"
            }
            return FullRestoreResult(
                ok = false,
                message = if (recovery.needsAttention) "$base（${recovery.message}）" else base,
                categories = selection.ordered(),
                skippedConflicts = effectivePlan.shelfPlan?.items
                    ?.count { it.action == BookRestoreAction.CONFLICT } ?: 0,
                skippedInvalid = invalidCount(effectivePlan),
                warnings = warnings,
                rollbackFailed = rollbackFailed,
            )
        }
    }

    private data class BookRestoreOutcome(
        val published: Int,
        val conflicts: Int,
        val conflictNames: Set<String>,
        val journal: RestoreJournal,
    )

    private fun restoreBookFiles(
        parsed: ParsedFullBackup,
        plan: ShelfRestorePlan,
        journal: RestoreJournal,
        onProgress: BackupProgressListener?,
        persist: (RestoreJournal) -> RestoreJournal,
    ): BookRestoreOutcome {
        val restores = plan.items.filter { it.action == BookRestoreAction.RESTORE }
        if (restores.isEmpty()) return BookRestoreOutcome(0, 0, emptySet(), journal)
        val totalBytes = saturatedSum(restores.map { it.entry.size })
        var doneBytes = 0L
        var published = 0
        var conflicts = 0
        val conflictNames = LinkedHashSet<String>()
        val directory = files.bookDirectory()
        var current = journal
        ZipFile(parsed.archive).use { zip ->
            for ((index, item) in restores.withIndex()) {
                val entry = zip.getEntry(item.entry.path)
                    ?: throw ReadingBackupException("备份缺少书籍文件：${item.entry.path}")
                val name = item.entry.bookName ?: throw ReadingBackupException("书籍条目缺少文件名")
                FullBackupCodec.validateBookName(name, "恢复书籍")
                val target = File(directory, name)
                if (target.exists()) {
                    if (target.isFile &&
                        BookDigest.sha256(target).equals(item.entry.sha256, ignoreCase = true)
                    ) {
                        current = persist(withoutBook(current, name))
                        continue
                    }
                    conflicts++
                    conflictNames.add(name)
                    current = persist(withoutBook(current, name))
                    continue
                }
                val temp = File(directory, ".summer-restore-${UUID.randomUUID()}.tmp")
                current = persist(
                    current.copy(
                        books = current.books.map {
                            if (it.name == name) it.copy(temporaryFile = temp.name) else it
                        },
                        tempFiles = (current.tempFiles + temp.name).distinct(),
                    ),
                )
                try {
                    var written = 0L
                    val digest = MessageDigest.getInstance("SHA-256")
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(temp).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                written += read
                                if (written > Limits.MAX_FULL_BACKUP_ENTRY_BYTES) {
                                    throw ReadingBackupException("书籍文件超出大小上限：$name")
                                }
                                doneBytes += read
                                onProgress?.invoke(
                                    BackupProgress(
                                        stage = "恢复书籍",
                                        done = index,
                                        total = restores.size,
                                        bytesDone = doneBytes,
                                        bytesTotal = totalBytes,
                                        label = name,
                                    ),
                                )
                            }
                            output.flush()
                            output.fd.sync()
                        }
                    }
                    if (written != item.entry.size) throw ReadingBackupException("书籍文件大小校验失败：$name")
                    val sha = BookDigest.hex(digest.digest())
                    if (!sha.equals(item.entry.sha256, ignoreCase = true)) {
                        throw ReadingBackupException("书籍文件 SHA-256 校验失败：$name")
                    }
                    when (BookFileCoordinator.publish(temp, target, overwrite = false)) {
                        BookFileCoordinator.Result.Saved -> {
                            published++
                            current = persist(
                                current.copy(
                                    books = current.books.map {
                                        if (it.name == name) {
                                            it.copy(published = true, temporaryFile = null)
                                        } else {
                                            it
                                        }
                                    },
                                    tempFiles = current.tempFiles - temp.name,
                                ),
                            )
                        }
                        BookFileCoordinator.Result.Conflict -> {
                            if (target.isFile &&
                                BookDigest.sha256(target).equals(item.entry.sha256, ignoreCase = true)
                            ) {
                                temp.delete()
                                current = persist(withoutBook(current, name))
                            } else {
                                conflicts++
                                conflictNames.add(name)
                                temp.delete()
                                current = persist(withoutBook(current, name))
                            }
                        }
                        else -> throw ReadingBackupException("书籍文件写入失败：$name")
                    }
                } catch (error: Exception) {
                    temp.delete()
                    current = runCatching {
                        persist(current.copy(tempFiles = current.tempFiles - temp.name))
                    }.getOrElse { current }
                    throw error
                }
            }
        }
        return BookRestoreOutcome(published, conflicts, conflictNames, current)
    }

    private fun withoutBook(journal: RestoreJournal, name: String): RestoreJournal =
        journal.copy(
            books = journal.books.filterNot { it.name == name },
            tempFiles = journal.books.filter { it.name == name }
                .mapNotNull { it.temporaryFile }
                .fold(journal.tempFiles.toSet()) { acc, temp -> acc - temp }
                .toList(),
        )

    private fun writePreferences(
        plan: FullRestorePlan,
        runtimeConflictNames: Set<String>,
        warnings: MutableList<String>,
        onProgress: BackupProgressListener?,
        onCategoryCompleted: (BackupCategory) -> Unit,
    ) {
        if (plan.shelfPlan != null) {
            onProgress?.invoke(BackupProgress(stage = "写入书架", total = 1))
            val restored = plan.shelfPlan.restoredNames - runtimeConflictNames
            val pins = LinkedHashMap<String, Boolean>()
            for (book in plan.shelfPlan.shelf.books) {
                if (book.pinned && book.identity.name in restored) pins[book.identity.name] = true
            }
            if (!stores.shelf.replacePinned(pins)) throw ReadingBackupException("书架置顶写入失败")
            val collections = plan.shelfPlan.shelf.collections.mapNotNull { collection ->
                val members = collection.books.filter { it in restored }
                if (members.isEmpty()) null
                else com.dsh.watchreader.data.preferences.ReadingCollection(collection.name, members)
            }
            val autoIgnored = plan.shelfPlan.shelf.autoIgnored.filter { it in restored }.toSet()
            if (!stores.collections.replaceAll(collections, autoIgnored)) {
                throw ReadingBackupException("合集数据写入失败")
            }
            val order = plan.shelfPlan.shelf.order.filter { it in restored }.distinct()
            if (!shelfPreferences.setOrder(order)) throw ReadingBackupException("书架顺序写入失败")
            onCategoryCompleted(BackupCategory.BOOKS)
        }
        if (plan.statsPlan != null) {
            onProgress?.invoke(BackupProgress(stage = "写入阅读时长", total = 1))
            val backup = plan.statsPlan.backup
            val values = ReadingStatsBackupValues(
                totalSeconds = backup.totalSeconds,
                days = backup.days.associate { it.date to it.seconds },
                bookSeconds = backup.books.associate { it.name to it.seconds },
                dayBooks = backup.dayBooks.map { DayBookReading(it.date, it.name, it.seconds, it.progress) },
                lastPercent = backup.lastPercent.associate { it.name to it.percent },
            )
            if (!stores.statistics.replaceAll(values)) throw ReadingBackupException("阅读时长写入失败")
            if (!stores.sessions.clearJournal()) throw ReadingBackupException("阅读会话日志清理失败")
            onCategoryCompleted(BackupCategory.READING_STATS)
        }
        if (plan.bookmarksPlan != null) {
            onProgress?.invoke(BackupProgress(stage = "写入书签", total = 1))
            val pendingRaw = if (plan.bookmarksPlan.pending.isEmpty()) null
            else FullBackupCodec.encodeBookmarkPending(plan.bookmarksPlan.pending)
            if (!stores.bookmarks.replaceAll(plan.bookmarksPlan.writes, pendingRaw)) {
                throw ReadingBackupException("书签写入失败")
            }
            onCategoryCompleted(BackupCategory.BOOKMARKS)
        }
        if (plan.progressPlan != null) {
            onProgress?.invoke(BackupProgress(stage = "写入阅读进度", total = 1))
            val progresses = LinkedHashMap<String, ReadingProgressStore.Progress>()
            for ((name, progress) in plan.progressPlan.writes) {
                progresses[name] = ReadingProgressStore.Progress(
                    chapter = progress.chapter,
                    offset = progress.offset,
                    percent = progress.percent,
                    title = progress.chapterTitle,
                    lastRead = progress.lastReadAt,
                )
            }
            val pendingRaw = if (plan.progressPlan.pending.isEmpty()) null
            else ReadingBackupExporter.pendingJsonArray(plan.progressPlan.pending)
            if (!stores.progress.replaceAll(
                    progresses,
                    plan.progressPlan.lastBookName,
                    plan.progressPlan.readingActive,
                    pendingRaw,
                )
            ) {
                throw ReadingBackupException("阅读进度写入失败")
            }
            onCategoryCompleted(BackupCategory.READING_PROGRESS)
        }
        if (plan.settingsPlan != null) {
            onProgress?.invoke(BackupProgress(stage = "写入设置", total = 1))
            val values = plan.settingsPlan.backup.entries.associate { it.key to it.value }
            val write = stores.settings.restore(values)
            if (!write.committed) throw ReadingBackupException("设置写入失败")
            if (write.puts.isEmpty() && values.isNotEmpty()) {
                warnings.add("没有可识别的设置项，已保留本机设置")
            }
            warnings.addAll(write.warnings)
            onCategoryCompleted(BackupCategory.SETTINGS)
        }
    }

    private fun verify(
        plan: FullRestorePlan,
        runtimeConflictNames: Set<String>,
        warnings: MutableList<String>,
    ) {
        plan.shelfPlan?.let { shelf ->
            val restored = shelf.restoredNames - runtimeConflictNames
            val expectedPins = shelf.shelf.books.filter { it.pinned && it.identity.name in restored }
                .associate { it.identity.name to true }
            if (stores.shelf.snapshotPinned() != expectedPins) throw ReadingBackupException("书架置顶验证失败")
            val expectedCollections = shelf.shelf.collections.mapNotNull { collection ->
                val members = collection.books.filter { it in restored }
                if (members.isEmpty()) null
                else com.dsh.watchreader.data.preferences.ReadingCollection(collection.name, members)
            }
            if (stores.collections.list() != expectedCollections) throw ReadingBackupException("合集验证失败")
            val expectedOrder = shelf.shelf.order.filter { it in restored }.distinct()
            if (shelfPreferences.order != expectedOrder) throw ReadingBackupException("书架顺序验证失败")
            for (item in shelf.items) {
                if (item.action == BookRestoreAction.CONFLICT || item.action == BookRestoreAction.INVALID) continue
                val file = files.bookFile(item.entry.bookName ?: continue)
                    ?: throw ReadingBackupException("书籍文件验证失败")
                if (file.length() != item.entry.size) throw ReadingBackupException("书籍文件大小验证失败")
            }
        }
        plan.statsPlan?.let { stats ->
            val expected = stats.backup
            val actual = stores.statistics.snapshotForBackup()
            if (actual.totalSeconds != expected.totalSeconds) throw ReadingBackupException("累计时长验证失败")
            if (actual.days != expected.days.associate { it.date to it.seconds }) {
                throw ReadingBackupException("每日时长验证失败")
            }
            if (actual.bookSeconds != expected.books.associate { it.name to it.seconds }) {
                throw ReadingBackupException("分书时长验证失败")
            }
            val expectedDetails = expected.dayBooks.map { DayBookReading(it.date, it.name, it.seconds, it.progress) }
            if (actual.dayBooks != expectedDetails) throw ReadingBackupException("每日明细验证失败")
            if (actual.lastPercent != expected.lastPercent.associate { it.name to it.percent }) {
                throw ReadingBackupException("进度基线验证失败")
            }
        }
        plan.bookmarksPlan?.let { bookmarks ->
            val actual = stores.bookmarks.snapshotAll()
            if (actual.keys != bookmarks.writes.keys) throw ReadingBackupException("书签书籍验证失败")
            for ((name, expected) in bookmarks.writes) {
                if (!sameBookmarks(actual[name].orEmpty(), expected)) {
                    throw ReadingBackupException("书签内容验证失败：$name")
                }
            }
            val expectedPending = if (bookmarks.pending.isEmpty()) null
            else FullBackupCodec.encodeBookmarkPending(bookmarks.pending)
            if ((stores.bookmarks.pendingRaw() ?: "") != (expectedPending ?: "")) {
                throw ReadingBackupException("书签待匹配验证失败")
            }
        }
        plan.progressPlan?.let { progress ->
            for ((name, expected) in progress.writes) {
                val actual = stores.progress.read(name)
                if (actual.chapter != expected.chapter || actual.offset != expected.offset ||
                    actual.percent != expected.percent || actual.title != expected.chapterTitle ||
                    actual.lastRead != expected.lastReadAt
                ) {
                    throw ReadingBackupException("阅读进度验证失败：$name")
                }
            }
            if (stores.sessions.lastBook() != progress.lastBookName) {
                throw ReadingBackupException("最近阅读书籍验证失败")
            }
            if (stores.sessions.isActive() != (progress.readingActive && progress.lastBookName != null)) {
                throw ReadingBackupException("阅读会话状态验证失败")
            }
        }
        plan.settingsPlan?.let { settings ->
            val expected = settings.backup.entries.associate { it.key to it.value }
            val actual = stores.settings.backupValues()
            for ((key, value) in expected) {
                val applied = when (val normalized = stores.settings.prepareRestore(mapOf(key to value)).puts[key]) {
                    null -> continue
                    else -> normalized
                }
                if (actual[key] != applied) throw ReadingBackupException("设置验证失败：$key")
            }
        }
    }

    private fun successResult(
        plan: FullRestorePlan,
        selection: BackupSelection,
        publishedBooks: Int,
        runtimeConflicts: Int,
        warnings: List<String>,
    ): FullRestoreResult {
        val shelfCount = plan.shelfPlan?.items
            ?.count { it.action == BookRestoreAction.MATCHED || it.action == BookRestoreAction.RESTORE }
            ?.minus(runtimeConflicts)
            ?.coerceAtLeast(0)
            ?: 0
        val bookmarkCount = plan.bookmarksPlan?.writes?.values?.sumOf { it.size } ?: 0
        val progressCount = plan.progressPlan?.writes?.size ?: 0
        val statsCount = plan.statsPlan?.backup?.recordCount ?: 0
        val settingCount = plan.settingsPlan?.backup?.entries
            ?.let { stores.settings.prepareRestore(it.associate { entry -> entry.key to entry.value }).applied }
            ?: 0
        val counts = LinkedHashMap<BackupCategory, Int>()
        for (category in selection.ordered()) {
            counts[category] = when (category) {
                BackupCategory.BOOKS -> shelfCount
                BackupCategory.READING_STATS -> statsCount
                BackupCategory.BOOKMARKS -> bookmarkCount
                BackupCategory.READING_PROGRESS -> progressCount
                BackupCategory.SETTINGS -> settingCount
            }
        }
        val planConflicts = plan.shelfPlan?.items?.count { it.action == BookRestoreAction.CONFLICT } ?: 0
        val conflicts = planConflicts + runtimeConflicts
        val invalid = invalidCount(plan)
        val pendingBookmarks = plan.bookmarksPlan?.pending?.sumOf { it.bookmarks.size } ?: 0
        val pendingProgress = plan.progressPlan?.pending?.size ?: 0
        val partial = conflicts > 0 || invalid > 0
        val message = buildString {
            append(if (partial) "部分恢复完成：" else "恢复完成：")
            val parts = ArrayList<String>()
            if (plan.shelfPlan != null) {
                parts.add("书籍 $shelfCount 本可用（写入 $publishedBooks 本）")
            }
            if (plan.bookmarksPlan != null) {
                parts.add("书签 $bookmarkCount 个")
                if (pendingBookmarks > 0) parts.add("待匹配 $pendingBookmarks 个")
            }
            if (plan.progressPlan != null) {
                parts.add("进度 $progressCount 本")
                if (pendingProgress > 0) parts.add("待匹配 $pendingProgress 本")
            }
            if (plan.statsPlan != null) parts.add("统计 $statsCount 条")
            if (plan.settingsPlan != null) parts.add("设置 $settingCount 项")
            append(parts.joinToString(" · "))
            if (conflicts > 0) append("；跳过同名冲突 $conflicts 本")
        }
        return FullRestoreResult(
            ok = true,
            message = message,
            categories = selection.ordered(),
            counts = counts,
            restoredBooks = publishedBooks,
            restoredBookmarks = bookmarkCount,
            restoredProgress = progressCount,
            restoredStats = statsCount,
            restoredSettings = settingCount,
            skippedConflicts = conflicts,
            skippedInvalid = invalid,
            pendingBookmarks = pendingBookmarks,
            pendingProgress = pendingProgress,
            warnings = warnings,
            partial = partial,
            failedItems = 0,
        )
    }

    private fun failure(message: String, plan: FullRestorePlan): FullRestoreResult = FullRestoreResult(
        ok = false,
        message = message,
        categories = plan.selection.ordered(),
        skippedConflicts = plan.shelfPlan?.items?.count { it.action == BookRestoreAction.CONFLICT } ?: 0,
        skippedInvalid = invalidCount(plan),
    )

    private fun invalidCount(plan: FullRestorePlan): Int =
        (plan.shelfPlan?.items?.count { it.action == BookRestoreAction.INVALID } ?: 0) +
            (plan.bookmarksPlan?.invalidItems ?: 0) +
            (plan.progressPlan?.invalid ?: 0)

    private fun saturatedSum(values: Iterable<Long>): Long {
        var total = 0L
        for (value in values) {
            if (value < 0) continue
            total = if (total > Long.MAX_VALUE - value) Long.MAX_VALUE else total + value
        }
        return total
    }

    private fun sameBookmarks(left: List<Bookmark>, right: List<Bookmark>): Boolean {
        if (left.size != right.size) return false
        return left.indices.all { index ->
            val a = left[index]
            val b = right[index]
            a.chapter == b.chapter && a.offset == b.offset && a.percent == b.percent &&
                a.title == b.title && a.snippet == b.snippet && a.createdAt == b.createdAt
        }
    }
}
