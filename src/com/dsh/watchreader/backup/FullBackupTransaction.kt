package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.reading.ReadingSessionRegistry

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
    /** 书籍文件发布：临时文件、SHA 校验、发布记录与事务日志推进。 */
    private val bookRestorer = FullBackupBookRestorer(files)

    /** 五类偏好写入：书架/合集/时长/书签/进度/设置。 */
    private val preferenceRestorer = FullBackupPreferenceRestorer(stores, shelfPreferences)

    /** 写入完成后的逐类复核，不一致即抛错触发回滚。 */
    private val verifier = FullBackupRestoreVerifier(files, stores, shelfPreferences)

    fun execute(
        parsed: ParsedFullBackup,
        plan: FullRestorePlan,
        onProgress: BackupProgressListener? = null,
    ): FullRestoreResult {
        if (ReadingSessionRegistry.hasOpenReader()) {
            return FullRestoreResults.failure("请先退回书架（退出阅读器），再恢复数据", plan)
        }
        val selection = plan.selection
        if (selection.isEmpty) return FullRestoreResults.failure("请至少选择一个恢复类别", plan)
        for (category in selection.categories) {
            if (category !in parsed.categories) {
                return FullRestoreResults.failure("备份不包含${category.title}，不能恢复该类别", plan)
            }
        }

        val beforeReader = reader.snapshot()
        val beforeShelfView = shelfView.snapshot()
        val plannedBooks = RestoreJournalStore.plannedBooks(plan)
        val snapshotBytes = try {
            ReadingSnapshotCodec.encode(beforeReader).toByteArray(Charsets.UTF_8).size.toLong() +
                ReadingSnapshotCodec.encode(beforeShelfView).toByteArray(Charsets.UTF_8).size.toLong()
        } catch (error: Exception) {
            return FullRestoreResults.failure("无法保存恢复前快照：${error.message ?: "数据格式异常"}", plan)
        }
        val bookBytes = FullRestoreResults.saturatedSum(plannedBooks.map { it.sizeBytes })
        val space = RestorePreflight.check(
            bookDirectory = files.bookDirectory(),
            journalDirectory = journalStore.rootDirectory,
            bookBytes = bookBytes,
            snapshotBytes = snapshotBytes,
            probe = storageProbe,
        )
        if (!space.ok) return FullRestoreResults.failure(space.message, plan)

        val journal = try {
            journalStore.begin(
                backupId = parsed.manifest.backupId,
                selection = selection,
                readerSnapshot = beforeReader,
                shelfSnapshot = beforeShelfView,
                plannedBooks = plannedBooks,
            )
        } catch (error: Exception) {
            return FullRestoreResults.failure("无法创建恢复事务日志，尚未修改数据：${error.message ?: "写入失败"}", plan)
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
                val outcome = bookRestorer.restore(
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
            preferenceRestorer.write(effectivePlan, runtimeConflictNames, warnings, onProgress) { category ->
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
            verifier.verify(effectivePlan, runtimeConflictNames)
            onSettingsRestored()
            currentJournal = journalStore.update(currentJournal.copy(phase = RestorePhase.COMMITTING))
            val result = FullRestoreResults.success(
                plan = effectivePlan,
                selection = selection,
                publishedBooks = publishedBooks,
                runtimeConflicts = runtimeConflicts,
                warnings = warnings,
                settings = stores.settings,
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
                skippedInvalid = FullRestoreResults.invalidCount(effectivePlan),
                warnings = warnings,
                rollbackFailed = rollbackFailed,
            )
        }
    }
}
