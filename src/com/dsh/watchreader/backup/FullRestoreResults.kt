package com.dsh.watchreader.backup

import com.dsh.watchreader.data.preferences.SettingsDataStore

/** 恢复结果的统一构建：只依赖 effectivePlan 与已写入的统计，不再触碰存储。 */
internal object FullRestoreResults {
    fun success(
        plan: FullRestorePlan,
        selection: BackupSelection,
        publishedBooks: Int,
        runtimeConflicts: Int,
        warnings: List<String>,
        settings: SettingsDataStore,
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
            ?.let { settings.prepareRestore(it.associate { entry -> entry.key to entry.value }).applied }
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

    fun failure(message: String, plan: FullRestorePlan): FullRestoreResult = FullRestoreResult(
        ok = false,
        message = message,
        categories = plan.selection.ordered(),
        skippedConflicts = plan.shelfPlan?.items?.count { it.action == BookRestoreAction.CONFLICT } ?: 0,
        skippedInvalid = invalidCount(plan),
    )

    fun invalidCount(plan: FullRestorePlan): Int =
        (plan.shelfPlan?.items?.count { it.action == BookRestoreAction.INVALID } ?: 0) +
            (plan.bookmarksPlan?.invalidItems ?: 0) +
            (plan.progressPlan?.invalid ?: 0)

    fun saturatedSum(values: Iterable<Long>): Long {
        var total = 0L
        for (value in values) {
            if (value < 0) continue
            total = if (total > Long.MAX_VALUE - value) Long.MAX_VALUE else total + value
        }
        return total
    }
}
