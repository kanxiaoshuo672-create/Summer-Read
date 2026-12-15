package com.dsh.watchreader.backup

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.DayBookReading
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.preferences.ReadingProgressStore
import com.dsh.watchreader.data.preferences.ReadingStatsBackupValues

/** 把已确认的恢复计划写入五类 reader/书架偏好，逐类别完成回调。 */
internal class FullBackupPreferenceRestorer(
    private val stores: ReaderStores,
    private val shelfPreferences: ShelfPreferences,
) {
    fun write(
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
            val ids = LinkedHashMap<String, String>()
            val titles = LinkedHashMap<String, String>()
            val duplicateNames = backup.books.groupBy { it.name }.filter { it.value.size > 1 }.keys
            for (book in backup.books) {
                val target = if (book.bookId != null && book.name in duplicateNames) {
                    stores.identities.setTitle(book.bookId, book.name)
                    book.bookId
                } else if (book.bookId != null) {
                    stores.identities.bind(book.name, book.bookId)
                } else {
                    stores.identities.idFor(book.name)
                } ?: throw ReadingBackupException("书籍身份写入失败：${book.name}")
                ids[book.bookId ?: book.name] = target
                titles[target] = book.name
            }
            val booksById = LinkedHashMap<String, Int>()
            for (book in backup.books) {
                val target = ids[book.bookId ?: book.name] ?: continue
                booksById[target] = book.seconds
            }
            val dayBooksById = backup.dayBooks.map { detail ->
                val target = detail.bookId?.let { ids[it] }
                    ?: ids[detail.name]
                    ?: stores.identities.idFor(detail.name)
                    ?: throw ReadingBackupException("每日明细身份写入失败：${detail.name}")
                titles.putIfAbsent(target, detail.name)
                DayBookReading(detail.date, detail.name, detail.seconds, detail.progress, target)
            }
            val percentById = LinkedHashMap<String, Int>()
            for (item in backup.lastPercent) {
                val target = item.bookId?.let { ids[it] }
                    ?: ids[item.name]
                    ?: stores.identities.idFor(item.name)
                    ?: throw ReadingBackupException("进度基线身份写入失败：${item.name}")
                titles.putIfAbsent(target, item.name)
                percentById[target] = item.percent
            }
            val values = ReadingStatsBackupValues(
                totalSeconds = backup.totalSeconds,
                days = backup.days.associate { it.date to it.seconds },
                bookSeconds = backup.books.associate { it.name to it.seconds },
                dayBooks = backup.dayBooks.map { DayBookReading(it.date, it.name, it.seconds, it.progress) },
                lastPercent = backup.lastPercent.associate { it.name to it.percent },
                bookSecondsById = booksById,
                dayBooksById = dayBooksById,
                lastPercentById = percentById,
                titlesById = titles,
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
}
