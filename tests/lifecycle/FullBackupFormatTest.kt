package com.dsh.watchreader.backup

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.preferences.ReadingCollection
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FullBackupFormatTest {
    private val today = LocalDate.now().toString()
    private val now = System.currentTimeMillis()

    private fun identity(name: String, content: String): BackupBookIdentity =
        BackupBookIdentity(name, bookFormatOf(name), content.toByteArray().size.toLong(),
            BookDigest.hex(java.security.MessageDigest.getInstance("SHA-256").digest(content.toByteArray())), null)

    private fun settings() = SettingsBackup(listOf(
        SettingBackupEntry("font", "int", 18),
        SettingBackupEntry("theme", "int", 2),
        SettingBackupEntry("clean", "bool", true),
    ))

    private fun stats() = StatsBackup(
        totalSeconds = 600,
        days = listOf(ReadingBackupDay(today, 600)),
        books = listOf(StatsBookSeconds("a.txt", 300), StatsBookSeconds("b.epub", 300)),
        dayBooks = listOf(ReadingBackupDayBook(today, "a.txt", 600, 5)),
        lastPercent = listOf(StatsLastPercent("a.txt", 5)),
    )

    private fun bookmarks() = BookmarksBackup(listOf(
        BookmarkBookBackup(identity("a.txt", "A"), listOf(Bookmark(1, 20, 10, "标题", "摘录", 123L))),
    ))

    private fun progress() = ProgressBackup(
        books = listOf(ProgressBookBackup(identity("a.txt", "A"), ReadingBackupProgress(1, 20, 10, "第二章", now - 1000))),
        lastBookName = "a.txt",
        lastBookProgress = ReadingBackupProgress(1, 20, 10, "第二章", now - 1000),
        readingActive = false,
    )

    private fun shelf() = ShelfBackup(
        books = listOf(
            BackupShelfBook(identity("a.txt", "A"), true, "合集"),
            BackupShelfBook(identity("b.epub", "B"), false, null),
        ),
        order = listOf("b.epub", "a.txt"),
        collections = listOf(ReadingCollection("合集", listOf("a.txt"))),
        autoIgnored = listOf("b.epub"),
    )

    @Test
    fun allCategoryJsonRoundTripsAndUnknownFieldsAreIgnored() {
        val shelf = FullBackupCodec.parseShelf(
            JSONObject(FullBackupCodec.encodeShelf(shelf())).put("futureField", 1).toString(),
        )
        assertEquals(2, shelf.books.size)
        assertEquals(listOf("b.epub", "a.txt"), shelf.order)
        assertEquals("合集", shelf.collections.single().name)

        val stats = FullBackupCodec.parseStats(
            JSONObject(FullBackupCodec.encodeStats(stats())).put("futureField", JSONArray()).toString(),
        )
        assertEquals(600, stats.totalSeconds)
        assertEquals(1, stats.dayBooks.size)
        assertEquals(5, stats.lastPercent.single().percent)

        val bookmarks = FullBackupCodec.parseBookmarks(
            JSONObject(FullBackupCodec.encodeBookmarks(bookmarks())).put("futureField", true).toString(),
        )
        assertEquals(1, bookmarks.bookmarkCount)
        assertEquals("标题", bookmarks.books.single().bookmarks.single().title)

        val progress = FullBackupCodec.parseProgress(
            JSONObject(FullBackupCodec.encodeProgress(progress())).put("futureField", "x").toString(),
            now,
        )
        assertEquals(1, progress.progressCount)
        assertEquals("a.txt", progress.lastBookName)

        val settings = FullBackupCodec.parseSettings(
            JSONObject(FullBackupCodec.encodeSettings(settings())).put("futureField", 1).toString(),
        )
        assertEquals(3, settings.count)
        assertEquals(18, settings.get("font")?.intValue)
    }

    @Test
    fun corruptJsonAndOversizedEntriesAreRejected() {
        assertThrows(BackupFormatException::class.java) { FullBackupCodec.parseShelf("{") }
        assertThrows(BackupFormatException::class.java) { FullBackupCodec.parseStats("not json") }
        assertThrows(BackupFormatException::class.java) { FullBackupCodec.parseBookmarks("[]") }
        assertThrows(BackupFormatException::class.java) { FullBackupCodec.parseProgress("null") }
        assertThrows(BackupFormatException::class.java) { FullBackupCodec.parseSettings("null") }
        val manifest = JSONObject()
            .put("app", "Summer Read")
            .put("format", "summer-read-full")
            .put("formatVersion", 1)
            .put("backupId", "backup-1")
            .put("createdAt", now - 1000)
            .put("timeZone", "Asia/Shanghai")
            .put("categories", JSONArray().put("SETTINGS"))
            .put("files", JSONArray().put(
                JSONObject().put("path", "data/settings.json")
                    .put("size", Limits.MAX_FULL_BACKUP_ENTRY_BYTES + 1)
                    .put("sha256", "a".repeat(64))
                    .put("category", "SETTINGS"),
            ))
        assertThrows(BackupFormatException::class.java) {
            FullBackupCodec.parseManifest(manifest.toString(), now)
        }
    }

    @Test
    fun unknownSettingFieldParsesButIsNotAppliedByDataStore() {
        val parsed = FullBackupCodec.parseSettings(
            """{"entries":[{"key":"futureSetting","type":"int","value":7}]}""",
        )
        assertEquals(7, parsed.get("futureSetting")?.intValue)
    }

    @Test
    fun manifestRoundTripAndFutureVersionRejected() {
        val manifest = FullBackupManifest(
            formatVersion = 1,
            backupId = "backup-1",
            createdAt = now - 1000,
            createdAtText = "2026-12-12 12:00:00",
            timeZone = "Asia/Shanghai",
            appVersion = "9.2.0",
            platform = "android",
            categories = listOf(BackupCategory.SETTINGS),
            counts = mapOf(BackupCategory.SETTINGS to 1),
            files = listOf(
                BackupManifestFile("data/settings.json", 10, "a".repeat(64), BackupCategory.SETTINGS),
            ),
            bookBytes = 0,
        )
        val parsed = FullBackupCodec.parseManifest(FullBackupCodec.encodeManifest(manifest), now)
        assertEquals(manifest, parsed)
        val future = JSONObject(FullBackupCodec.encodeManifest(manifest)).put("formatVersion", 99)
        assertThrows(BackupFormatException::class.java) {
            FullBackupCodec.parseManifest(future.toString(), now)
        }
    }

    @Test
    fun manifestRejectsDuplicateAndTraversalPaths() {
        val base = JSONObject()
            .put("app", "Summer Read")
            .put("format", "summer-read-full")
            .put("formatVersion", 1)
            .put("backupId", "backup-1")
            .put("createdAt", now - 1000)
            .put("timeZone", "Asia/Shanghai")
            .put("categories", JSONArray().put("SETTINGS"))
            .put("counts", JSONObject().put("SETTINGS", 1))
            .put("files", JSONArray()
                .put(JSONObject().put("path", "../evil").put("size", 1)
                    .put("sha256", "a".repeat(64)).put("category", "SETTINGS")))
        assertThrows(BackupFormatException::class.java) {
            FullBackupCodec.parseManifest(base.toString(), now)
        }

        val duplicate = JSONObject(base.toString())
        duplicate.put("files", JSONArray()
            .put(JSONObject().put("path", "data/settings.json").put("size", 1)
                .put("sha256", "a".repeat(64)).put("category", "SETTINGS"))
            .put(JSONObject().put("path", "data/settings.json").put("size", 1)
                .put("sha256", "a".repeat(64)).put("category", "SETTINGS")))
        assertThrows(BackupFormatException::class.java) {
            FullBackupCodec.parseManifest(duplicate.toString(), now)
        }
    }

    @Test
    fun manifestRejectsNonNormalizedAndWhitespacePaths() {
        fun manifest(path: String): String = JSONObject()
            .put("app", "Summer Read")
            .put("format", "summer-read-full")
            .put("formatVersion", 1)
            .put("backupId", "backup-1")
            .put("createdAt", now - 1000)
            .put("timeZone", "Asia/Shanghai")
            .put("categories", JSONArray().put("SETTINGS"))
            .put("counts", JSONObject().put("SETTINGS", 1))
            .put("files", JSONArray().put(
                JSONObject().put("path", path).put("size", 1)
                    .put("sha256", "a".repeat(64)).put("category", "SETTINGS"),
            ))
            .toString()
        assertThrows(BackupFormatException::class.java) {
            FullBackupCodec.parseManifest(manifest("data/settings.json "), now)
        }
        assertThrows(BackupFormatException::class.java) {
            FullBackupCodec.parseManifest(manifest("data/setting\u0301s.json"), now)
        }
    }

    @Test
    fun backupManifestAcceptsLegacyNfdBookNamesButStillRejectsNormalizationCollisions() {
        val nfd = "cafe\u0301.txt"
        val nfc = "caf\u00e9.txt"
        fun manifestFor(vararg names: String) = FullBackupManifest(
            formatVersion = 1,
            backupId = "backup-1",
            createdAt = now - 1000,
            createdAtText = "",
            timeZone = "Asia/Shanghai",
            appVersion = "9.3.8",
            platform = "android",
            categories = listOf(BackupCategory.BOOKS),
            counts = mapOf(BackupCategory.BOOKS to names.size),
            files = names.map {
                BackupManifestFile("books/$it", 1, "a".repeat(64), BackupCategory.BOOKS, it, "TXT")
            },
            bookBytes = names.size.toLong(),
        )

        val parsed = FullBackupCodec.parseManifest(
            FullBackupCodec.encodeManifest(manifestFor(nfd)),
            now,
        )
        assertEquals(nfd, parsed.files.single().bookName)

        assertThrows(BackupFormatException::class.java) {
            FullBackupCodec.parseManifest(
                FullBackupCodec.encodeManifest(manifestFor(nfd, nfc)),
                now,
            )
        }
    }

    @Test
    fun archiveRoundTripAndTamperDetection() {
        val root = Files.createTempDirectory("full-backup-test").toFile()
        try {
            val books = root.resolve("books").apply { mkdirs() }
            val a = books.resolve("a.txt").apply { writeText("A") }
            val b = books.resolve("b.epub").apply { writeText("B") }
            val snapshot = snapshot(root, a, b)
            val zip = root.resolve("backup.zip")
            val exported = FullBackupExporter.export(snapshot, zip, "9.2.0", now = now)
            assertTrue(zip.length() > 0)
            assertEquals(2, exported.manifest.counts[BackupCategory.BOOKS])
            val parsed = FullBackupValidator.inspect(zip, now)
            assertEquals(setOf(BackupCategory.BOOKS, BackupCategory.READING_STATS,
                BackupCategory.BOOKMARKS, BackupCategory.READING_PROGRESS, BackupCategory.SETTINGS),
                parsed.categories)
            assertEquals(2, parsed.shelf!!.books.size)
            assertEquals("a.txt", parsed.progress!!.lastBookName)

            val tampered = root.resolve("tampered.zip")
            rewriteZip(zip, tampered) { name, bytes ->
                if (name == "books/a.txt") "X".toByteArray() else bytes
            }
            assertThrows(ReadingBackupException::class.java) {
                FullBackupValidator.inspect(tampered, now)
            }

            val missing = root.resolve("missing.zip")
            rewriteZip(zip, missing) { name, bytes -> if (name == "books/b.epub") null else bytes }
            assertThrows(ReadingBackupException::class.java) {
                FullBackupValidator.inspect(missing, now)
            }

            val extra = root.resolve("extra.zip")
            rewriteZip(zip, extra, add = "data/extra.json" to "{}".toByteArray()) { _, bytes -> bytes }
            assertThrows(ReadingBackupException::class.java) {
                FullBackupValidator.inspect(extra, now)
            }

            val empty = root.resolve("empty.zip").apply { writeBytes(ByteArray(0)) }
            assertThrows(ReadingBackupException::class.java) {
                FullBackupValidator.inspect(empty, now)
            }
            val junk = root.resolve("junk.zip").apply { writeText("not a zip") }
            assertThrows(ReadingBackupException::class.java) {
                FullBackupValidator.inspect(junk, now)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun archiveRejectsDuplicateEntryNames() {
        val root = Files.createTempDirectory("full-backup-dup").toFile()
        try {
            val books = root.resolve("books").apply { mkdirs() }
            val a = books.resolve("a.txt").apply { writeText("A") }
            val b = books.resolve("b.epub").apply { writeText("B") }
            val zip = root.resolve("backup.zip")
            FullBackupExporter.export(snapshot(root, a, b), zip, "9.2.0", now = now)
            val duplicate = root.resolve("duplicate.zip")
            writeDuplicateZip(duplicate, "data/settings.json", "{}".toByteArray())
            assertThrows(ReadingBackupException::class.java) {
                FullBackupValidator.inspect(duplicate, now)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun archiveRejectsTruncatedFile() {
        val root = Files.createTempDirectory("full-backup-truncated").toFile()
        try {
            val books = root.resolve("books").apply { mkdirs() }
            val a = books.resolve("a.txt").apply { writeText("A") }
            val b = books.resolve("b.epub").apply { writeText("B") }
            val zip = root.resolve("backup.zip")
            FullBackupExporter.export(snapshot(root, a, b), zip, "9.2.0", now = now)
            val bytes = zip.readBytes()
            zip.writeBytes(bytes.copyOf(bytes.size * 2 / 3))
            assertThrows(ReadingBackupException::class.java) {
                FullBackupValidator.inspect(zip, now)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun archiveRejectsExtremeCompressionRatio() {
        val root = Files.createTempDirectory("full-backup-ratio").toFile()
        try {
            val books = root.resolve("books").apply { mkdirs() }
            val a = books.resolve("a.txt").apply { writeBytes(ByteArray(8 * 1024 * 1024)) }
            val b = books.resolve("b.epub").apply { writeText("B") }
            val zip = root.resolve("backup.zip")
            assertThrows(ReadingBackupException::class.java) {
                FullBackupExporter.export(snapshot(root, a, b), zip, "9.2.0", now = now)
            }
            assertFalse(zip.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun snapshot(root: File, a: File, b: File): FullBackupSnapshot {
        fun file(name: String, f: File, content: String): BackupBookFile = BackupBookFile(
            name = name,
            format = bookFormatOf(name),
            file = f,
            sizeBytes = f.length(),
            modifiedAt = f.lastModified(),
            sha256 = BookDigest.sha256(f),
            contentFingerprint = null,
        )
        val prefs = mapOf(
            "font" to 18,
            "line" to 170,
            "theme" to 2,
            "dpi" to 320,
            "fontface" to 1,
            "clean" to true,
            "bright" to -1,
            "tapPage" to true,
            "haptics" to true,
            "hapticStrength" to 60,
            "autospeed" to 120,
            "crownSensitivity" to 100,
            "crownDirectionReversed" to false,
            "touchSensitivity" to 100,
            "sec_total" to 600,
            "d:$today" to 600,
            "sec:a.txt" to 300,
            "sec:b.epub" to 300,
            "dbs:$today|a.txt" to 600,
            "dbp:$today|a.txt" to 5,
            "lp:a.txt" to 5,
            "bm:a.txt" to """[{"ch":1,"of":20,"pc":10,"ti":"标题","sn":"摘录","at":123}]""",
            "ch:a.txt" to 1,
            "of:a.txt" to 20,
            "pc:a.txt" to 10,
            "ct:a.txt" to "第二章",
            "t:a.txt" to now - 1000,
            "lastbook" to "a.txt",
            "reading" to false,
            "pin:a.txt" to true,
            "collections.v1" to """[{"name":"合集","books":["a.txt"]}]""",
            "autoignore.v1" to """["b.epub"]""",
        )
        val settingsStore = com.dsh.watchreader.data.preferences.SettingsDataStore(
            com.dsh.watchreader.data.preferences.PreferenceFiles.of(FakePrefs(prefs)),
        )
        return FullBackupSnapshot(
            selection = BackupSelection.all(),
            createdAt = now,
            createdAtText = "2026-12-12 12:00:00",
            timeZone = "Asia/Shanghai",
            readerPrefs = prefs,
            shelfViewPrefs = mapOf("library_view_custom_order" to """["b.epub","a.txt"]"""),
            shelf = shelf(),
            stats = stats(),
            bookmarks = bookmarks(),
            progress = progress(),
            settings = SettingsBackup(settingsStore.backupValues(prefs).map { (k, v) ->
                when (v) {
                    is Int -> SettingBackupEntry(k, "int", v)
                    is Boolean -> SettingBackupEntry(k, "bool", v)
                    else -> SettingBackupEntry(k, "string", v.toString())
                }
            }),
            books = listOf(file("a.txt", a, "A"), file("b.epub", b, "B")),
        )
    }

    private class FakePrefs(private val values: Map<String, Any?>) :
        android.content.SharedPreferences {
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun edit(): android.content.SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit
    }

    /** 手工写一个含两个同名条目的 ZIP；ZipOutputStream 默认禁止重复名称。 */
    private fun writeDuplicateZip(target: File, name: String, data: ByteArray) {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val crc = java.util.zip.CRC32().apply { update(data) }.value
        val out = java.io.ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        fun le16(value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
        }
        fun le32(value: Long) {
            out.write((value and 0xFF).toInt())
            out.write(((value ushr 8) and 0xFF).toInt())
            out.write(((value ushr 16) and 0xFF).toInt())
            out.write(((value ushr 24) and 0xFF).toInt())
        }
        repeat(2) {
            offsets.add(out.size())
            le32(0x04034b50)
            le16(20)
            le16(0)
            le16(0)
            le16(0)
            le16(0)
            le32(crc)
            le32(data.size.toLong())
            le32(data.size.toLong())
            le16(nameBytes.size)
            le16(0)
            out.write(nameBytes)
            out.write(data)
        }
        val centralOffset = out.size()
        for (offset in offsets) {
            le32(0x02014b50)
            le16(20)
            le16(20)
            le16(0)
            le16(0)
            le16(0)
            le16(0)
            le32(crc)
            le32(data.size.toLong())
            le32(data.size.toLong())
            le16(nameBytes.size)
            le16(0)
            le16(0)
            le16(0)
            le16(0)
            le32(0)
            le32(offset.toLong())
            out.write(nameBytes)
        }
        val centralSize = out.size() - centralOffset
        le32(0x06054b50)
        le16(0)
        le16(0)
        le16(2)
        le16(2)
        le32(centralSize.toLong())
        le32(centralOffset.toLong())
        le16(0)
        target.writeBytes(out.toByteArray())
    }

    private fun rewriteZip(
        source: File,
        target: File,
        add: Pair<String, ByteArray>? = null,
        transform: (String, ByteArray) -> ByteArray?,
    ) {
        ZipFile(source).use { zip ->
            ZipOutputStream(FileOutputStream(target)).use { out ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val bytes = zip.getInputStream(entry).readBytes()
                    val replaced = transform(entry.name, bytes) ?: continue
                    out.putNextEntry(ZipEntry(entry.name))
                    out.write(replaced)
                    out.closeEntry()
                }
                if (add != null) {
                    out.putNextEntry(ZipEntry(add.first))
                    out.write(add.second)
                    out.closeEntry()
                }
            }
        }
    }
}
