package com.dsh.watchreader.backup

import java.util.UUID
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.contracts.BookPublishResult
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** 书籍发布的累计结果。 */
internal data class BookRestoreOutcome(
    val published: Int,
    val conflicts: Int,
    val conflictNames: Set<String>,
    val journal: RestoreJournal,
)

/** 把备份中的书籍文件发布到本地书库，并同步推进事务日志中的临时/发布记录。 */
internal class FullBackupBookRestorer(private val files: BookFileAccess) {
    fun restore(
        parsed: ParsedFullBackup,
        plan: ShelfRestorePlan,
        journal: RestoreJournal,
        onProgress: BackupProgressListener?,
        persist: (RestoreJournal) -> RestoreJournal,
    ): BookRestoreOutcome {
        val restores = plan.items.filter { it.action == BookRestoreAction.RESTORE }
        if (restores.isEmpty()) return BookRestoreOutcome(0, 0, emptySet(), journal)
        val totalBytes = FullRestoreResults.saturatedSum(restores.map { it.entry.size })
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
                    when (files.publish(temp, target, overwrite = false)) {
                        BookPublishResult.Saved -> {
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
                        BookPublishResult.Conflict -> {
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
}
