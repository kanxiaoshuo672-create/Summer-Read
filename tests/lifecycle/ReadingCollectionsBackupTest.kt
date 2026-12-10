package com.dsh.watchreader.backup

import com.dsh.watchreader.data.preferences.ReadingCollection
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingCollectionsBackupTest {
    private val now = System.currentTimeMillis()
    private val today = LocalDate.now().toString()

    private fun backup(collections: List<ReadingCollection>?): ReadingBackup = ReadingBackup(
        format = ReadingBackupFormat.CURRENT,
        backupId = "backup-1234",
        exportedAt = now - 10_000,
        exportedAtText = "2026-12-10 12:00:00",
        timeZone = "Asia/Shanghai",
        totalSeconds = 60,
        days = listOf(ReadingBackupDay(today, 60)),
        books = listOf(
            ReadingBackupBook("a.epub", "EPUB", 1024L, null, 30, null),
            ReadingBackupBook("b.epub", "EPUB", 1024L, null, 30, null),
        ),
        lastBook = null,
        pending = emptyList(),
        collections = collections,
    )

    @Test
    fun collectionsRoundTripThroughJson() {
        val source = listOf(ReadingCollection("星海", listOf("a.epub", "b.epub")))
        val result = ReadingBackupValidator.parse(ReadingBackupExporter.toJson(backup(source)), now)
        assertTrue(result is ReadingBackupValidator.ParseResult.Success)
        val parsed = (result as ReadingBackupValidator.ParseResult.Success).backup
        assertEquals(source, parsed.collections)
    }

    @Test
    fun absentFieldMeansKeepLocalCollections() {
        val json = JSONObject(ReadingBackupExporter.toJson(backup(emptyList()))).apply { remove("collections") }
        val result = ReadingBackupValidator.parse(json.toString(), now)
        val parsed = (result as ReadingBackupValidator.ParseResult.Success).backup
        assertNull(parsed.collections)
    }

    @Test
    fun legacyFormatHasNoCollections() {
        val legacy = JSONObject()
            .put("format", 1)
            .put("app", "Summer Read")
            .put("totalSeconds", 60)
            .put("days", org.json.JSONArray().put(JSONObject().put("date", today).put("seconds", 60)))
            .put("books", org.json.JSONArray().put(JSONObject().put("name", "a.epub").put("seconds", 60)))
        val result = ReadingBackupValidator.parse(legacy.toString(), now)
        assertTrue(result is ReadingBackupValidator.ParseResult.Success)
        assertNull((result as ReadingBackupValidator.ParseResult.Success).backup.collections)
    }

    @Test
    fun invalidCollectionBookNameRejectsBackup() {
        val json = JSONObject(ReadingBackupExporter.toJson(backup(null))).put(
            "collections",
            org.json.JSONArray().put(
                JSONObject().put("name", "坏合集").put("books", org.json.JSONArray().put("not-a-book")),
            ),
        )
        val result = ReadingBackupValidator.parse(json.toString(), now)
        assertTrue(result is ReadingBackupValidator.ParseResult.Failure)
    }
}
