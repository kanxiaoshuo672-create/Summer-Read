package com.dsh.watchreader.backup

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.ShelfPreferences
import com.dsh.watchreader.data.preferences.DayBookReading
import com.dsh.watchreader.data.preferences.ReaderStores

/** 写入完成后按计划逐类复核，任何不一致都抛 [ReadingBackupException] 触发回滚。 */
internal class FullBackupRestoreVerifier(
    private val files: BookFileAccess,
    private val stores: ReaderStores,
    private val shelfPreferences: ShelfPreferences,
) {
    fun verify(plan: FullRestorePlan, runtimeConflictNames: Set<String>) {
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
            verifyStatIdentities(expected, actual)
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

    private fun verifyStatIdentities(
        expected: StatsBackup,
        actual: com.dsh.watchreader.data.preferences.ReadingStatsBackupValues,
    ) {
        val usesIds = expected.books.any { !it.bookId.isNullOrBlank() } ||
            expected.dayBooks.any { !it.bookId.isNullOrBlank() } ||
            expected.lastPercent.any { !it.bookId.isNullOrBlank() }
        if (!usesIds) {
            if (actual.bookSeconds != expected.books.associate { it.name to it.seconds }) {
                throw ReadingBackupException("分书时长验证失败")
            }
            val expectedDetails = expected.dayBooks.map { DayBookReading(it.date, it.name, it.seconds, it.progress) }
            if (actual.dayBooks != expectedDetails) throw ReadingBackupException("每日明细验证失败")
            if (actual.lastPercent != expected.lastPercent.associate { it.name to it.percent }) {
                throw ReadingBackupException("进度基线验证失败")
            }
            return
        }
        val bindings = stores.identities.bindings()
        val duplicateNames = expected.books.groupBy { it.name }.filter { it.value.size > 1 }.keys
        val byKey = LinkedHashMap<String, String>()
        for (book in expected.books) {
            val target = if (book.bookId != null && book.name in duplicateNames) {
                book.bookId
            } else {
                bindings[book.name] ?: book.bookId ?: book.name
            }
            byKey[book.bookId ?: book.name] = target
        }
        val expectedBooks = LinkedHashMap<String, Int>()
        for (book in expected.books) expectedBooks[byKey[book.bookId ?: book.name] ?: continue] = book.seconds
        if (actual.bookSecondsById != expectedBooks) throw ReadingBackupException("分书时长验证失败")
        val expectedDetails = expected.dayBooks.map { detail ->
            val target = detail.bookId?.let { byKey[it] }
                ?: expected.books.firstOrNull { it.name == detail.name }?.let { byKey[it.bookId ?: it.name] }
                ?: bindings[detail.name]
                ?: throw ReadingBackupException("每日明细身份验证失败")
            DayBookReading(detail.date, detail.name, detail.seconds, detail.progress, target)
        }
        if (actual.dayBooksById != expectedDetails) throw ReadingBackupException("每日明细验证失败")
        val expectedPercent = LinkedHashMap<String, Int>()
        for (item in expected.lastPercent) {
            val target = item.bookId?.let { byKey[it] }
                ?: expected.books.firstOrNull { it.name == item.name }?.let { byKey[it.bookId ?: it.name] }
                ?: bindings[item.name]
                ?: throw ReadingBackupException("进度基线身份验证失败")
            expectedPercent[target] = item.percent
        }
        if (actual.lastPercentById != expectedPercent) throw ReadingBackupException("进度基线验证失败")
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
