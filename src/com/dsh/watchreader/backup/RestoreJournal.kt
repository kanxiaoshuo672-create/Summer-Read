package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.diagnostics.AppLog
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * 持久化恢复事务日志的版本。读取端遇到未知版本一律保留日志并请求人工处理，
 * 不能把未来版本当成空事务删除。
 */
internal object RestoreJournalFormat {
    const val VERSION = 1
    const val FILE_NAME = "journal.json"
    const val READER_SNAPSHOT = "reader-before.json"
    const val SHELF_SNAPSHOT = "shelf-view-before.json"
}

/** 恢复阶段；顺序与任务书一致，阶段之间只能前进或进入回滚。 */
internal enum class RestorePhase {
    PREPARING,
    SNAPSHOTTED,
    RESTORING_BOOKS,
    RESTORING_DATA,
    VERIFYING,
    COMMITTING,
    COMPLETED,
    ROLLING_BACK,
    ROLLED_BACK,
    FAILED_RECOVERY_REQUIRED,
}

/** 事务的粗粒度结果状态，和 [RestorePhase] 分开记录，便于启动恢复判断。 */
internal enum class RestoreJournalStatus {
    ACTIVE,
    COMPLETED,
    ROLLED_BACK,
    FAILED_RECOVERY_REQUIRED,
}

/** 事务计划新增的书籍；published 必须在原子发布成功后持久化。 */
internal data class RestoreJournalBook(
    val name: String,
    val sha256: String,
    val sizeBytes: Long,
    val published: Boolean = false,
    val temporaryFile: String? = null,
)

internal data class RestoreJournal(
    val version: Int = RestoreJournalFormat.VERSION,
    val transactionId: String,
    val backupId: String,
    val startedAt: Long,
    val updatedAt: Long,
    val phase: RestorePhase,
    val status: RestoreJournalStatus,
    val selectedCategories: List<BackupCategory>,
    val completedCategories: List<BackupCategory> = emptyList(),
    val snapshotDirectory: String,
    val readerSnapshotFile: String,
    val shelfSnapshotFile: String,
    val books: List<RestoreJournalBook> = emptyList(),
    val tempFiles: List<String> = emptyList(),
    val expectedReaderDigest: String? = null,
    val expectedShelfDigest: String? = null,
    val lastError: String? = null,
) {
    val isTerminal: Boolean
        get() = phase == RestorePhase.COMPLETED ||
            phase == RestorePhase.ROLLED_BACK ||
            phase == RestorePhase.FAILED_RECOVERY_REQUIRED
}

/** 日志目录里的一次读取结果；损坏的日志必须保留目录并让用户/日志看到原因。 */
internal data class LoadedRestoreJournal(
    val directory: File,
    val journal: RestoreJournal?,
    val error: String? = null,
) {
    val isUsable: Boolean get() = journal != null
}

/**
 * 恢复事务日志仓库。
 *
 * 目录布局：
 *   <root>/<transactionId>/journal.json
 *   <root>/<transactionId>/reader-before.json
 *   <root>/<transactionId>/shelf-view-before.json
 *
 * 所有文件都先写同目录临时文件、fsync，再用原子 move 替换。日志和快照都在
 * 应用私有目录，清理时只允许删除本仓库根目录下的直接子目录。
 */
internal class RestoreJournalStore(val rootDirectory: File) {
    fun begin(
        backupId: String,
        selection: BackupSelection,
        readerSnapshot: Map<String, Any?>,
        shelfSnapshot: Map<String, Any?>,
        plannedBooks: List<RestoreJournalBook>,
        now: Long = System.currentTimeMillis(),
    ): RestoreJournal {
        if (!rootDirectory.exists() && !rootDirectory.mkdirs()) {
            throw ReadingBackupException("无法创建恢复事务日志目录")
        }
        if (!rootDirectory.isDirectory) throw ReadingBackupException("恢复事务日志目录不可用")
        val transactionId = UUID.randomUUID().toString()
        val directory = File(rootDirectory, transactionId)
        if (!directory.mkdirs()) throw ReadingBackupException("无法创建恢复事务日志")
        var journal = RestoreJournal(
            transactionId = transactionId,
            backupId = backupId,
            startedAt = now,
            updatedAt = now,
            phase = RestorePhase.PREPARING,
            status = RestoreJournalStatus.ACTIVE,
            selectedCategories = selection.ordered(),
            snapshotDirectory = transactionId,
            readerSnapshotFile = RestoreJournalFormat.READER_SNAPSHOT,
            shelfSnapshotFile = RestoreJournalFormat.SHELF_SNAPSHOT,
            books = plannedBooks,
        )
        try {
            write(journal)
            writeSnapshot(directory, journal.readerSnapshotFile, readerSnapshot)
            writeSnapshot(directory, journal.shelfSnapshotFile, shelfSnapshot)
            journal = journal.copy(phase = RestorePhase.SNAPSHOTTED, updatedAt = System.currentTimeMillis())
            write(journal)
            return journal
        } catch (error: Exception) {
            // PREPARING/SNAPSHOTTED 阶段没有修改用户数据，清理失败也不会影响原数据；
            // 下一次启动会再次识别并清理。
            runCatching { delete(directory) }
            throw error
        }
    }

    fun update(journal: RestoreJournal, now: Long = System.currentTimeMillis()): RestoreJournal {
        val next = journal.copy(updatedAt = now)
        write(next)
        return next
    }

    fun markCompleted(journal: RestoreJournal): RestoreJournal =
        update(journal.copy(phase = RestorePhase.COMPLETED, status = RestoreJournalStatus.COMPLETED))

    fun markRolledBack(journal: RestoreJournal): RestoreJournal =
        update(journal.copy(phase = RestorePhase.ROLLED_BACK, status = RestoreJournalStatus.ROLLED_BACK))

    fun markFailed(journal: RestoreJournal, error: String?): RestoreJournal =
        update(
            journal.copy(
                phase = RestorePhase.FAILED_RECOVERY_REQUIRED,
                status = RestoreJournalStatus.FAILED_RECOVERY_REQUIRED,
                lastError = error?.take(2048),
            ),
        )

    fun loadAll(): List<LoadedRestoreJournal> {
        if (!rootDirectory.isDirectory) return emptyList()
        val directories = rootDirectory.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedBy { it.name }
            .orEmpty()
        return directories.map { load(it) }
    }

    fun load(directory: File): LoadedRestoreJournal {
        val journalFile = File(directory, RestoreJournalFormat.FILE_NAME)
        if (!journalFile.isFile) {
            return LoadedRestoreJournal(directory, null, "恢复事务缺少 journal.json")
        }
        return try {
            LoadedRestoreJournal(directory, decodeJournal(journalFile.readText(Charsets.UTF_8)))
        } catch (error: Exception) {
            LoadedRestoreJournal(directory, null, error.message ?: "恢复事务日志损坏")
        } catch (_: OutOfMemoryError) {
            LoadedRestoreJournal(directory, null, "恢复事务日志过大或内存不足")
        }
    }

    fun readSnapshot(journal: RestoreJournal, reader: Boolean): Map<String, Any?> {
        val directory = directoryOf(journal)
        val name = if (reader) journal.readerSnapshotFile else journal.shelfSnapshotFile
        val file = safeChild(directory, name)
        if (!file.isFile) throw ReadingBackupException("恢复事务快照缺失：$name")
        if (file.length() > MAX_SNAPSHOT_BYTES) throw ReadingBackupException("恢复事务快照过大")
        return try {
            ReadingSnapshotCodec.decode(file.readText(Charsets.UTF_8))
        } catch (error: ReadingBackupException) {
            throw error
        } catch (_: OutOfMemoryError) {
            throw ReadingBackupException("恢复事务快照过大或内存不足")
        } catch (_: StackOverflowError) {
            throw ReadingBackupException("恢复事务快照损坏")
        }
    }

    fun digest(snapshot: Map<String, Any?>): String =
        BookDigest.hex(
            MessageDigest.getInstance("SHA-256")
                .digest(ReadingSnapshotCodec.encode(snapshot).toByteArray(Charsets.UTF_8)),
        )

    fun directoryOf(journal: RestoreJournal): File {
        val directory = File(rootDirectory, journal.snapshotDirectory)
        if (!sameDirectory(directory, rootDirectory) && !isDirectChild(directory, rootDirectory)) {
            throw ReadingBackupException("恢复事务目录越界")
        }
        return directory
    }

    fun delete(journal: RestoreJournal) = delete(directoryOf(journal))

    fun delete(directory: File): Boolean {
        val root = rootDirectory.canonicalFile
        val target = directory.canonicalFile
        if (target.parentFile != root) {
            AppLog.w("Backup", "refuse to delete non-journal directory")
            return false
        }
        return target.deleteRecursively()
    }

    private fun write(journal: RestoreJournal) {
        if (journal.version != RestoreJournalFormat.VERSION) {
            throw ReadingBackupException("不支持的恢复事务日志版本")
        }
        val directory = directoryOf(journal)
        if (!directory.exists() && !directory.mkdirs()) {
            throw ReadingBackupException("无法创建恢复事务目录")
        }
        atomicWrite(File(directory, RestoreJournalFormat.FILE_NAME), encodeJournal(journal).toByteArray(Charsets.UTF_8))
    }

    private fun writeSnapshot(directory: File, name: String, snapshot: Map<String, Any?>) {
        val file = safeChild(directory, name)
        atomicWrite(file, ReadingSnapshotCodec.encode(snapshot).toByteArray(Charsets.UTF_8))
    }

    private fun encodeJournal(journal: RestoreJournal): String = JSONObject().apply {
        put("journalVersion", journal.version)
        put("transactionId", journal.transactionId)
        put("backupId", journal.backupId)
        put("startedAt", journal.startedAt)
        put("updatedAt", journal.updatedAt)
        put("phase", journal.phase.name)
        put("status", journal.status.name)
        put("selectedCategories", JSONArray(journal.selectedCategories.map { it.wire }))
        put("completedCategories", JSONArray(journal.completedCategories.map { it.wire }))
        put("snapshotDirectory", journal.snapshotDirectory)
        put("readerSnapshotFile", journal.readerSnapshotFile)
        put("shelfSnapshotFile", journal.shelfSnapshotFile)
        put("books", JSONArray().apply {
            for (book in journal.books) {
                put(JSONObject().apply {
                    put("name", book.name)
                    put("sha256", book.sha256)
                    put("sizeBytes", book.sizeBytes)
                    put("published", book.published)
                    book.temporaryFile?.let { put("temporaryFile", it) }
                })
            }
        })
        put("tempFiles", JSONArray(journal.tempFiles))
        journal.expectedReaderDigest?.let { put("expectedReaderDigest", it) }
        journal.expectedShelfDigest?.let { put("expectedShelfDigest", it) }
        journal.lastError?.let { put("lastError", it) }
    }.toString(2)

    private fun decodeJournal(text: String): RestoreJournal {
        val root = BackupJson.parseObject(text)
        val version = root.optInt("journalVersion", -1)
        if (version != RestoreJournalFormat.VERSION) {
            throw ReadingBackupException("不支持的恢复事务日志版本 $version")
        }
        val transactionId = root.optString("transactionId", "")
        if (!TRANSACTION_ID.matches(transactionId)) throw ReadingBackupException("恢复事务 ID 无效")
        val snapshotDirectory = root.optString("snapshotDirectory", "")
        if (snapshotDirectory != transactionId) throw ReadingBackupException("恢复事务快照目录无效")
        val phase = enumValue<RestorePhase>(root.optString("phase"), "恢复阶段")
        val status = enumValue<RestoreJournalStatus>(root.optString("status"), "事务状态")
        val selected = decodeCategories(root.optJSONArray("selectedCategories"), "恢复类别")
        val completed = decodeCategories(root.optJSONArray("completedCategories"), "已完成类别")
        val booksArray = root.optJSONArray("books") ?: JSONArray()
        if (booksArray.length() > Limits.MAX_FULL_BACKUP_ENTRIES) {
            throw ReadingBackupException("恢复事务书籍记录过多")
        }
        val books = ArrayList<RestoreJournalBook>(booksArray.length())
        for (i in 0 until booksArray.length()) {
            val item = booksArray.optJSONObject(i) ?: throw ReadingBackupException("恢复事务书籍记录损坏")
            val name = item.optString("name", "")
            FullBackupCodec.validateBookName(name, "恢复事务书籍")
            val sha = item.optString("sha256", "")
            if (!SHA.matches(sha)) throw ReadingBackupException("恢复事务书籍 SHA-256 无效")
            val size = item.optLong("sizeBytes", -1L)
            if (size < 0 || size > Limits.MAX_FULL_BACKUP_ENTRY_BYTES) {
                throw ReadingBackupException("恢复事务书籍大小无效")
            }
            books.add(
                RestoreJournalBook(
                    name = name,
                    sha256 = sha,
                    sizeBytes = size,
                    published = item.optBoolean("published", false),
                    temporaryFile = item.optString("temporaryFile", "").takeIf { it.isNotEmpty() },
                ),
            )
        }
        val tempArray = root.optJSONArray("tempFiles") ?: JSONArray()
        if (tempArray.length() > Limits.MAX_FULL_BACKUP_ENTRIES) {
            throw ReadingBackupException("恢复事务临时文件记录过多")
        }
        val temps = ArrayList<String>(tempArray.length())
        for (i in 0 until tempArray.length()) {
            val name = tempArray.optString(i, "")
            if (name.isEmpty() || name.contains('/') || name.contains('\\') || name == "." || name == "..") {
                throw ReadingBackupException("恢复事务临时文件名无效")
            }
            temps.add(name)
        }
        val startedAt = root.optLong("startedAt", 0L)
        if (startedAt <= 0) throw ReadingBackupException("恢复事务开始时间无效")
        return RestoreJournal(
            version = version,
            transactionId = transactionId,
            backupId = root.optString("backupId", "").take(128),
            startedAt = startedAt,
            updatedAt = root.optLong("updatedAt", startedAt),
            phase = phase,
            status = status,
            selectedCategories = selected,
            completedCategories = completed,
            snapshotDirectory = snapshotDirectory,
            readerSnapshotFile = safeSnapshotName(root.optString("readerSnapshotFile")),
            shelfSnapshotFile = safeSnapshotName(root.optString("shelfSnapshotFile")),
            books = books,
            tempFiles = temps,
            expectedReaderDigest = root.optString("expectedReaderDigest", "").takeIf { SHA.matches(it) },
            expectedShelfDigest = root.optString("expectedShelfDigest", "").takeIf { SHA.matches(it) },
            lastError = root.optString("lastError", "").takeIf { it.isNotEmpty() }?.take(2048),
        )
    }

    private fun decodeCategories(array: JSONArray?, label: String): List<BackupCategory> {
        if (array == null) return emptyList()
        if (array.length() > BackupCategory.entries.size) throw ReadingBackupException("${label}过多")
        val result = ArrayList<BackupCategory>(array.length())
        for (i in 0 until array.length()) {
            val raw = array.optString(i, "")
            val category = BackupCategory.fromWire(raw) ?: throw ReadingBackupException("${label}无效：$raw")
            if (category !in result) result.add(category)
        }
        return result
    }

    private inline fun <reified T : Enum<T>> enumValue(raw: String, label: String): T =
        try {
            enumValueOf<T>(raw)
        } catch (_: Exception) {
            throw ReadingBackupException("${label}无效：$raw")
        }

    private fun safeSnapshotName(raw: String): String {
        if (raw != RestoreJournalFormat.READER_SNAPSHOT && raw != RestoreJournalFormat.SHELF_SNAPSHOT) {
            throw ReadingBackupException("恢复事务快照文件名无效")
        }
        return raw
    }

    private fun safeChild(directory: File, name: String): File {
        if (name.isEmpty() || name.contains('/') || name.contains('\\') || name == "." || name == "..") {
            throw ReadingBackupException("恢复事务文件名无效")
        }
        return File(directory, name)
    }

    private fun isDirectChild(directory: File, root: File): Boolean =
        directory.canonicalFile.parentFile == root.canonicalFile

    private fun sameDirectory(left: File, right: File): Boolean =
        left.canonicalFile == right.canonicalFile

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val directory = target.parentFile ?: throw ReadingBackupException("恢复事务路径无效")
        if (!directory.exists() && !directory.mkdirs()) {
            throw ReadingBackupException("无法创建恢复事务目录")
        }
        val temp = File(directory, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                // 少数文件系统不支持 ATOMIC_MOVE；同目录 move 仍然不会跨文件系统。
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    companion object {
        const val MAX_SNAPSHOT_BYTES = 32L * 1024L * 1024L
        private val TRANSACTION_ID = Regex("[A-Fa-f0-9-]{36}")
        private val SHA = Regex("[0-9a-f]{64}")

        /** 生成恢复事务计划中的新增书籍记录；只有 RESTORE 动作才会写文件。 */
        fun plannedBooks(plan: FullRestorePlan): List<RestoreJournalBook> =
            plan.shelfPlan?.items
                ?.filter { it.action == BookRestoreAction.RESTORE }
                ?.map { item ->
                    RestoreJournalBook(
                        name = item.entry.bookName ?: throw ReadingBackupException("书籍条目缺少文件名"),
                        sha256 = item.entry.sha256.lowercase(),
                        sizeBytes = item.entry.size,
                    )
                }
                .orEmpty()
    }
}

/**
 * SharedPreferences 快照的带类型 JSON 编码。
 *
 * 快照包含 String / Int / Long / Float / Boolean / Set<String> / null；遇到
 * 其他类型直接失败，不能静默丢弃，否则回滚会制造新的数据差异。
 */
internal object ReadingSnapshotCodec {
    private const val MAX_KEYS = 100_000
    private const val MAX_BYTES = 32L * 1024L * 1024L

    fun encode(snapshot: Map<String, Any?>): String {
        val values = JSONObject()
        for (key in snapshot.keys.sorted()) {
            values.put(key, encodeValue(snapshot[key]))
        }
        return JSONObject().put("format", 1).put("values", values).toString()
    }

    fun decode(text: String): Map<String, Any?> {
        if (text.length > MAX_BYTES) throw ReadingBackupException("恢复快照过大")
        val root = try {
            BackupJson.parseObject(text)
        } catch (_: Exception) {
            throw ReadingBackupException("恢复快照 JSON 损坏")
        }
        if (root.optInt("format", -1) != 1) throw ReadingBackupException("恢复快照格式不受支持")
        val values = root.optJSONObject("values") ?: throw ReadingBackupException("恢复快照缺少 values")
        if (values.length() > MAX_KEYS) throw ReadingBackupException("恢复快照键过多")
        val result = LinkedHashMap<String, Any?>()
        val keys = values.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val encoded = values.optJSONObject(key) ?: throw ReadingBackupException("恢复快照值损坏")
            result[key] = decodeValue(encoded)
        }
        return result
    }

    private fun encodeValue(value: Any?): JSONObject = when (value) {
        null -> JSONObject().put("type", "null")
        is String -> JSONObject().put("type", "string").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Long -> JSONObject().put("type", "long").put("value", value)
        is Float -> JSONObject().put("type", "float").put("value", value.toDouble())
        is Boolean -> JSONObject().put("type", "bool").put("value", value)
        is Set<*> -> {
            val values = value.map {
                it as? String ?: throw ReadingBackupException("恢复快照包含非文本集合")
            }
            JSONObject().put("type", "string_set").put("value", JSONArray(values))
        }
        else -> throw ReadingBackupException("恢复快照包含不支持的类型：${value::class.java.simpleName}")
    }

    private fun decodeValue(encoded: JSONObject): Any? = when (val type = encoded.optString("type")) {
        "null" -> null
        "string" -> encoded.optString("value")
        "int" -> encoded.optInt("value")
        "long" -> encoded.optLong("value")
        "float" -> encoded.optDouble("value").toFloat()
        "bool" -> encoded.optBoolean("value")
        "string_set" -> {
            val array = encoded.optJSONArray("value") ?: throw ReadingBackupException("恢复快照集合损坏")
            val values = LinkedHashSet<String>(array.length())
            for (i in 0 until array.length()) {
                values.add(array.optString(i))
            }
            values
        }
        else -> throw ReadingBackupException("恢复快照包含未知类型：$type")
    }
}
