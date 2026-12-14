package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.backup.BackupJson.parseObject
import com.dsh.watchreader.backup.BackupJson.requireString
import com.dsh.watchreader.backup.BackupJson.requireInt
import com.dsh.watchreader.backup.BackupJson.requireLong
import com.dsh.watchreader.backup.BackupJson.optionalString
import com.dsh.watchreader.backup.BackupJson.requireArray
import com.dsh.watchreader.backup.BackupJson.integral
import com.dsh.watchreader.backup.BackupJson.optionalLong
import com.dsh.watchreader.backup.BackupJson.validateBookName
import com.dsh.watchreader.backup.BackupJson.safePath
import com.dsh.watchreader.backup.BackupJson.validateFormat
import com.dsh.watchreader.backup.BackupJson.SHA
import com.dsh.watchreader.backup.BackupJson.BACKUP_ID
import com.dsh.watchreader.backup.BackupJson.CLOCK_SKEW_MS
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.time.ZoneId
import java.util.Locale

/** 备份清单（manifest）的编码、解析与版本兼容检查。 */
internal object FullBackupManifestCodec {
    // ---------------------------------------------------------------- manifest

    fun encodeManifest(manifest: FullBackupManifest): String = JSONObject().apply {
        put("app", FullBackupFormat.APP_NAME)
        put("format", FullBackupFormat.ID)
        put("formatVersion", manifest.formatVersion)
        put("backupId", manifest.backupId)
        put("createdAt", manifest.createdAt)
        put("createdAtText", manifest.createdAtText)
        put("timeZone", manifest.timeZone)
        put("appVersion", manifest.appVersion)
        put("platform", manifest.platform)
        put("categories", JSONArray(manifest.categories.map { it.wire }))
        put("counts", JSONObject().apply {
            for ((category, count) in manifest.counts) put(category.wire, count)
        })
        put("bookBytes", manifest.bookBytes)
        put("files", JSONArray().apply {
            for (file in manifest.files) put(encodeManifestFile(file))
        })
    }.toString(2)

    fun parseManifest(text: String, nowMs: Long = System.currentTimeMillis()): FullBackupManifest {
        val root = parseObject(text)
        val app = requireString(root, "app", "应用名", 64)
        if (app != FullBackupFormat.APP_NAME) throw BackupFormatException("不是 Summer Read 的完整备份")
        val format = requireString(root, "format", "备份格式", 64)
        if (format != FullBackupFormat.ID) throw BackupFormatException("不是 Summer Read 完整备份格式")
        val version = requireInt(root, "formatVersion", 1, Int.MAX_VALUE, "备份格式版本")
        if (!BackupCompatibility.supportsFullVersion(version)) {
            throw BackupFormatException("不支持的全量备份格式版本 $version，请升级 Summer Read")
        }
        val backupId = requireString(root, "backupId", "备份 ID", 64)
        if (!BACKUP_ID.matches(backupId)) throw BackupFormatException("备份 ID 无效")
        val createdAt = requireLong(root, "createdAt", 946684800000L, nowMs + CLOCK_SKEW_MS, "备份时间")
        val createdAtText = optionalString(root, "createdAtText", "备份时间文本", 64).orEmpty()
        val timeZone = requireString(root, "timeZone", "时区", 64).also {
            try {
                ZoneId.of(it)
            } catch (_: Exception) {
                throw BackupFormatException("备份时区无效")
            }
        }
        val appVersion = optionalString(root, "appVersion", "应用版本", 64).orEmpty()
        val platform = optionalString(root, "platform", "平台", 32).orEmpty()
        val categoriesArray = requireArray(root, "categories", BackupCategory.entries.size, "数据类别")
        val categories = ArrayList<BackupCategory>(categoriesArray.length())
        for (index in 0 until categoriesArray.length()) {
            val raw = categoriesArray.opt(index)
            if (raw !is String) throw BackupFormatException("数据类别第 ${index + 1} 项不是文本")
            val category = BackupCategory.fromWire(raw)
                ?: throw BackupFormatException("未知数据类别：$raw")
            if (category in categories) throw BackupFormatException("数据类别重复：${category.wire}")
            categories.add(category)
        }
        if (categories.isEmpty()) throw BackupFormatException("备份没有包含任何数据类别")

        val countsObject = root.optJSONObject("counts") ?: JSONObject()
        val counts = LinkedHashMap<BackupCategory, Int>()
        for (category in categories) {
            val value = countsObject.opt(category.wire)
            if (value == null) {
                counts[category] = 0
            } else {
                val count = integral(value) ?: throw BackupFormatException("${category.wire} 数量不是整数")
                if (count < 0 || count > Int.MAX_VALUE) throw BackupFormatException("${category.wire} 数量超出范围")
                counts[category] = count.toInt()
            }
        }
        val bookBytes = optionalLong(root, "bookBytes", 0L, Limits.MAX_FULL_BACKUP_TOTAL_BYTES, "书籍总大小") ?: 0L
        val filesArray = requireArray(root, "files", Limits.MAX_FULL_BACKUP_ENTRIES, "文件清单")
        val files = ArrayList<BackupManifestFile>(filesArray.length())
        val paths = HashSet<String>()
        val bookNames = HashSet<String>()
        for (index in 0 until filesArray.length()) {
            val item = filesArray.optJSONObject(index)
                ?: throw BackupFormatException("文件清单第 ${index + 1} 项不是对象")
            val file = parseManifestFile(item, categories)
            if (!paths.add(file.path)) throw BackupFormatException("文件清单有重复路径：${file.path}")
            file.bookName?.let { name ->
                // 大小写不敏感的文件系统（部分外置存储/FUSE）会把 A.txt 与 a.txt
                // 映射到同一个文件；也要按 NFC 比较，避免同一个视觉名称混入两种
                // Unicode 规范化形式。
                val comparable = Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT)
                if (!bookNames.add(comparable)) {
                    throw BackupFormatException("文件清单有重名书籍：$name")
                }
            }
            files.add(file)
        }
        return FullBackupManifest(
            formatVersion = version,
            backupId = backupId,
            createdAt = createdAt,
            createdAtText = createdAtText,
            timeZone = timeZone,
            appVersion = appVersion,
            platform = platform,
            categories = categories,
            counts = counts,
            files = files,
            bookBytes = bookBytes,
        )
    }

    private fun encodeManifestFile(file: BackupManifestFile): JSONObject = JSONObject().apply {
        put("path", file.path)
        put("size", file.size)
        put("sha256", file.sha256)
        put("category", file.category.wire)
        file.bookName?.let { put("bookName", it) }
        file.bookFormat?.let { put("bookFormat", it) }
    }

    private fun parseManifestFile(
        item: JSONObject,
        categories: List<BackupCategory>,
    ): BackupManifestFile {
        val path = requireString(item, "path", "文件路径", 1024)
        if (!safePath(path)) throw BackupFormatException("备份包含非法 ZIP 路径：$path")
        val categoryRaw = requireString(item, "category", "文件类别", 32)
        val category = BackupCategory.fromWire(categoryRaw)
            ?: throw BackupFormatException("文件类别无效：$categoryRaw")
        if (category !in categories) throw BackupFormatException("文件类别未在 categories 中声明：$categoryRaw")
        val size = requireLong(item, "size", 0L, Limits.MAX_FULL_BACKUP_ENTRY_BYTES, "文件大小")
        val sha = requireString(item, "sha256", "文件 SHA-256", 64).lowercase(Locale.ROOT)
        if (!SHA.matches(sha)) throw BackupFormatException("文件 SHA-256 无效：$path")
        val bookName = optionalString(item, "bookName", "书名", Limits.MAX_READING_BOOK_NAME)
        val bookFormat = optionalString(item, "bookFormat", "书籍格式", 16)
        if (bookName != null) {
            validateBookName(bookName, "备份书籍")
            if (bookFormat == null) throw BackupFormatException("书籍文件缺少格式")
            validateFormat(bookFormat)
            if (path != FullBackupFormat.BOOKS_DIR + bookName) {
                throw BackupFormatException("书籍路径与书名不一致：$path")
            }
            if (category != BackupCategory.BOOKS) throw BackupFormatException("书籍文件必须属于书架类别")
        } else {
            if (path != category.dataPath) throw BackupFormatException("数据文件路径不符合约定：$path")
            if (path.startsWith(FullBackupFormat.BOOKS_DIR)) throw BackupFormatException("书籍文件缺少 bookName")
        }
        return BackupManifestFile(path, size, sha, category, bookName, bookFormat)
    }

}
