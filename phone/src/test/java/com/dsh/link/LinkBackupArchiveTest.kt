package com.dsh.link

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

class LinkBackupArchiveTest {
    private val dir = Files.createTempDirectory("link-backup-test").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun readsReadingStatsAndBackupMetadata() {
        val archive = writeArchive(
            manifest = manifest(),
            stats = stats(),
        )
        val snapshot = LinkBackupArchive.parse(archive)
        assertEquals(archive.name, snapshot.backupName)
        assertEquals("Asia/Shanghai", snapshot.timeZone)
        assertEquals(3600, snapshot.totalSeconds)
        assertEquals(listOf(LinkDayReading("2026-12-14", 1200), LinkDayReading("2026-12-15", 2400)), snapshot.days)
        assertEquals(3600, snapshot.books.single().seconds)
        assertEquals("书 | 小说", snapshot.books.single().name)
        assertEquals(2400, snapshot.dayBooks.single().seconds)
        assertEquals(10, snapshot.dayBooks.single().progress)
    }

    @Test
    fun acceptsCustomBackupWithoutReadingStats() {
        val archive = writeArchive(manifest = manifest(categories = JSONArray().put("BOOKS")), stats = null)
        val snapshot = LinkBackupArchive.parse(archive)
        assertFalse(snapshot.hasStats)
        assertEquals(0, snapshot.totalSeconds)
        assertTrue(snapshot.days.isEmpty())
    }

    @Test
    fun rejectsDeclaredStatsWithoutDataEntry() {
        val archive = writeArchive(manifest = manifest(), stats = null)
        assertThrows(BackupArchiveException::class.java) { LinkBackupArchive.parse(archive) }
    }

    @Test
    fun rejectsWrongAppAndFutureFormat() {
        val wrongApp = writeArchive(
            manifest = manifest().put("app", "Other App"),
            stats = stats(),
        )
        assertThrows(BackupArchiveException::class.java) { LinkBackupArchive.parse(wrongApp) }
        val future = writeArchive(
            manifest = manifest().put("formatVersion", 2),
            stats = stats(),
        )
        assertThrows(BackupArchiveException::class.java) { LinkBackupArchive.parse(future) }
    }

    @Test
    fun snapshotRoundTripKeepsDisplayData() {
        val snapshot = LinkReadingSnapshot(
            backupName = "SummerRead-FullBackup-20261215-221000.zip",
            backupCreatedAt = 1765540000000,
            backupCreatedAtText = "2026-12-15 22:00:00",
            appVersion = "9.4.2",
            timeZone = "Asia/Shanghai",
            categories = listOf("BOOKS", "READING_STATS"),
            archiveSize = 1024,
            receivedAt = 1765540001000,
            totalSeconds = 3600,
            days = listOf(LinkDayReading("2026-12-15", 2400)),
            books = listOf(LinkBookReading("书 | 小说", "id-1", 3600)),
            dayBooks = listOf(LinkDayBookReading("2026-12-15", "书 | 小说", "id-1", 2400, 10)),
        )
        val decoded = LinkReadingSnapshot.decode(snapshot.encode())!!
        assertEquals(snapshot, decoded)
        assertTrue(decoded.zone.id == "Asia/Shanghai")
    }

    private fun manifest(categories: JSONArray = JSONArray().apply {
        put("BOOKS"); put("READING_STATS"); put("BOOKMARKS"); put("READING_PROGRESS"); put("SETTINGS")
    }): JSONObject = JSONObject()
        .put("app", "Summer Read")
        .put("format", "summer-read-full")
        .put("formatVersion", 1)
        .put("createdAt", 1765540000000L)
        .put("createdAtText", "2026-12-15 22:00:00")
        .put("timeZone", "Asia/Shanghai")
        .put("appVersion", "9.4.2")
        .put("categories", categories)

    private fun stats(): JSONObject = JSONObject()
        .put("totalSeconds", 3600)
        .put("days", JSONArray()
            .put(JSONObject().put("date", "2026-12-14").put("seconds", 1200))
            .put(JSONObject().put("date", "2026-12-15").put("seconds", 2400)))
        .put("books", JSONArray()
            .put(JSONObject().put("name", "书 | 小说").put("bookId", "id-1").put("seconds", 3600)))
        .put("dayBooks", JSONArray()
            .put(JSONObject().put("date", "2026-12-15").put("name", "书 | 小说")
                .put("bookId", "id-1").put("seconds", 2400).put("progress", 10)))

    private fun writeArchive(manifest: JSONObject, stats: JSONObject?): File {
        val file = File(dir, "SummerRead-FullBackup-20261215-221000-${System.nanoTime()}.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (stats != null) {
                zip.putNextEntry(ZipEntry("data/reading_stats.json"))
                zip.write(stats.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }
}
