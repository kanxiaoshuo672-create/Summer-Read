package com.dsh.watchreader.backup

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.data.ReadingDays
import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingCollectionsCodec
import com.dsh.watchreader.data.preferences.ReadingPreferenceKeys
import com.dsh.watchreader.reading.ReadingSessionCheckpoint
import com.dsh.watchreader.reading.ReadingSessionClock
import com.dsh.watchreader.reading.ReadingSessionRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ReadingBackupTest {
    private val now = System.currentTimeMillis()
    private val today = java.time.LocalDate.now().toString()

    private fun progress(chapter: Int = 1, offset: Int = 20) = ReadingBackupProgress(
        chapter = chapter,
        offset = offset,
        percent = 15,
        chapterTitle = "第二章",
        lastReadAt = now - 60_000,
    )

    private fun book(
        name: String,
        seconds: Int,
        p: ReadingBackupProgress? = null,
        size: Long? = 1024L,
        fingerprint: String? = "a".repeat(64),
    ) = ReadingBackupBook(name, "TXT", size, fingerprint, seconds, p)

    private fun backup(
        books: List<ReadingBackupBook>,
        days: List<ReadingBackupDay> = listOf(ReadingBackupDay(today, 60)),
        total: Int = books.sumOf { it.seconds },
        last: ReadingBackupLastBook? = null,
        dayBooks: List<ReadingBackupDayBook> = emptyList(),
    ) = ReadingBackup(
        format = ReadingBackupFormat.CURRENT,
        backupId = "backup-1234",
        exportedAt = now - 10_000,
        exportedAtText = "2026-12-09 18:00:00",
        timeZone = "Asia/Shanghai",
        totalSeconds = total,
        days = days,
        books = books,
        lastBook = last ?: books.firstOrNull { it.progress != null }?.let {
            ReadingBackupLastBook(it.name, it.progress)
        },
        pending = emptyList(),
        dayBooks = dayBooks,
    )

    private fun parse(value: ReadingBackup): ReadingBackup {
        val result = ReadingBackupValidator.parse(ReadingBackupExporter.toJson(value), now)
        assertTrue(result is ReadingBackupValidator.ParseResult.Success)
        return (result as ReadingBackupValidator.ParseResult.Success).backup
    }

    @Test
    fun multipleBookProgressAndSecondsRoundTrip() {
        val source = backup(
            listOf(
                book("a.txt", 100, progress(1, 10)),
                book("b.txt", 200, progress(2, 20)),
                book("c.epub", 300, progress(3, 30)),
            ),
        )
        val parsed = parse(source)
        assertEquals(3, parsed.books.size)
        assertEquals(listOf(100, 200, 300), parsed.books.map { it.seconds })
        assertEquals(listOf(1, 2, 3), parsed.books.mapNotNull { it.progress?.chapter })
        assertEquals(600, parsed.totalSeconds)
        assertEquals("b.txt", parsed.books[1].name)
    }

    @Test
    fun dailyStatsRoundTrip() {
        val source = backup(
            listOf(book("a.txt", 500, progress())),
            days = listOf(
                ReadingBackupDay("2026-12-08", 200),
                ReadingBackupDay(today, 300),
            ),
        )
        val parsed = parse(source)
        assertEquals(2, parsed.days.size)
        assertEquals(200, parsed.days.first { it.date == "2026-12-08" }.seconds)
        assertEquals(300, parsed.days.first { it.date == today }.seconds)
    }

    @Test
    fun dailyBookDetailsRoundTrip() {
        val source = backup(
            listOf(book("a.txt", 500, progress())),
            days = listOf(ReadingBackupDay(today, 500)),
            dayBooks = listOf(ReadingBackupDayBook(today, "a.txt", 500, 15)),
        )
        val parsed = parse(source)
        assertEquals(1, parsed.dayBooks.size)
        assertEquals(today, parsed.dayBooks.single().date)
        assertEquals("a.txt", parsed.dayBooks.single().name)
        assertEquals(500, parsed.dayBooks.single().seconds)
        assertEquals(15, parsed.dayBooks.single().progress)
    }

    @Test
    fun badDailyBookDetailsAreRejected() {
        val unknown = backup(
            listOf(book("a.txt", 10, progress())),
            dayBooks = listOf(ReadingBackupDayBook(today, "b.txt", 10, 1)),
        )
        assertTrue(
            ReadingBackupValidator.parse(ReadingBackupExporter.toJson(unknown), now)
                is ReadingBackupValidator.ParseResult.Failure,
        )
        val badProgress = backup(
            listOf(book("a.txt", 10, progress())),
            dayBooks = listOf(
                ReadingBackupDayBook(today, "a.txt", 10, Limits.MAX_READING_BACKUP_DAY_PROGRESS + 1),
            ),
        )
        assertTrue(
            ReadingBackupValidator.parse(ReadingBackupExporter.toJson(badProgress), now)
                is ReadingBackupValidator.ParseResult.Failure,
        )
    }

    @Test
    fun snapshotReadsDailyDetailsForExport() {
        val store = FakeStore(mutableMapOf(
            "dbs:$today|a.txt" to 30,
            "dbp:$today|a.txt" to 3,
            "dbs:$today|b.txt" to 20,
        ))
        val snapshot = ReadingBackupRepository(store).snapshot()
        assertEquals(2, snapshot.dayBooks.size)
        val a = snapshot.dayBooks.first { it.name == "a.txt" }
        assertEquals(30, a.seconds)
        assertEquals(3, a.progress)
        assertEquals(20, snapshot.dayBooks.first { it.name == "b.txt" }.seconds)
    }

    @Test
    fun v2RestoreWritesDailyDetailsAndDropsStaleOnes() {
        val source = backup(
            listOf(book("a.txt", 100, progress(1, 10))),
            days = listOf(ReadingBackupDay(today, 100)),
            dayBooks = listOf(ReadingBackupDayBook(today, "a.txt", 100, 9)),
        )
        val parsed = parse(source)
        val store = FakeStore(mutableMapOf(
            "dbs:$today|old.txt" to 30,
            "dbp:$today|old.txt" to 4,
        ))
        val repository = ReadingBackupRepository(store)
        val local = mapOf("a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10))
        val plan = ReadingBackupImporter.plan(parsed, local, setOf("a.txt"), emptyList(), now)
        assertTrue(repository.apply(plan))
        assertEquals(100, store.snapshotValue["dbs:$today|a.txt"])
        assertEquals(9, store.snapshotValue["dbp:$today|a.txt"])
        assertNull(store.snapshotValue["dbs:$today|old.txt"])
        assertNull(store.snapshotValue["dbp:$today|old.txt"])
    }

    @Test
    fun sanitizerClampsDetailSecondsToDayTotal() {
        val normalized = ReadingBackupSanitizer.normalize(
            storedTotalSeconds = 120,
            days = linkedMapOf("2026-12-08" to 80, today to 60),
            bookSeconds = listOf(100),
            dayBooks = listOf(
                ReadingBackupDayBook("2026-12-08", "a.txt", 70, 5),
                ReadingBackupDayBook(today, "a.txt", 50, 4),
            ),
        )
        assertEquals(2, normalized.dayBooks.size)
        assertEquals(60, normalized.dayBooks.first { it.date == "2026-12-08" }.seconds)
        assertEquals(50, normalized.dayBooks.first { it.date == today }.seconds)
    }

    @Test
    fun totalBelowBookSumIsRejected() {
        val bad = backup(listOf(book("a.txt", 100, progress())), total = 99)
        val result = ReadingBackupValidator.parse(ReadingBackupExporter.toJson(bad), now)
        assertTrue(result is ReadingBackupValidator.ParseResult.Failure)
        assertEquals("总阅读时长小于书籍时长之和", (result as ReadingBackupValidator.ParseResult.Failure).message)
    }

    @Test
    fun totalAboveBookSumIsAcceptedForLegacyData() {
        val legacy = backup(listOf(book("a.txt", 100, progress())), total = 150)
        val parsed = parse(legacy)
        assertEquals(150, parsed.totalSeconds)
        assertEquals(100, parsed.books.single().seconds)
    }

    @Test
    fun sanitizerKeepsLargerTotalAndClampsOldestDay() {
        val normalized = ReadingBackupSanitizer.normalize(
            storedTotalSeconds = 120,
            days = linkedMapOf("2026-12-08" to 80, today to 60),
            bookSeconds = listOf(100),
        )
        assertEquals(120, normalized.totalSeconds)
        assertEquals(
            listOf(ReadingBackupDay("2026-12-08", 60), ReadingBackupDay(today, 60)),
            normalized.days,
        )
    }

    @Test
    fun sanitizerPrefersBookSumWhenStoredTotalIsStale() {
        val normalized = ReadingBackupSanitizer.normalize(
            storedTotalSeconds = 50,
            days = linkedMapOf(today to 40),
            bookSeconds = listOf(100, 20),
        )
        assertEquals(120, normalized.totalSeconds)
        assertEquals(listOf(ReadingBackupDay(today, 40)), normalized.days)
    }

    @Test
    fun legacyBackupParsesWithoutProgress() {
        val legacy = backup(
            listOf(book("a.txt", 600)),
            total = 600,
        ).copy(format = ReadingBackupFormat.LEGACY, backupId = null, books = listOf(book("a.txt", 600, p = null)))
        val parsed = parse(legacy)
        assertTrue(parsed.isLegacy)
        assertNull(parsed.books.single().progress)
        assertEquals(600, parsed.totalSeconds)
    }

    @Test
    fun corruptAndOversizeAndUnknownVersionAreRejected() {
        assertTrue(ReadingBackupValidator.parse("{bad", now) is ReadingBackupValidator.ParseResult.Failure)
        assertTrue(ReadingBackupValidator.parse("null", now) is ReadingBackupValidator.ParseResult.Failure)
        assertTrue(ReadingBackupValidator.parse("{\"format\":2}", now) is ReadingBackupValidator.ParseResult.Failure)
        val oversize = "{\"format\":2,\"pad\":\"" + "x".repeat((2 * 1024 * 1024) + 2) + "\"}"
        val large = ReadingBackupValidator.parse(oversize, now)
        assertEquals("备份文件过大", (large as ReadingBackupValidator.ParseResult.Failure).message)
        val unknown = JSONObject(ReadingBackupExporter.toJson(backup(listOf(book("a.txt", 1, progress()))))).put("format", 9)
        val rejected = ReadingBackupValidator.parse(unknown.toString(), now)
        assertTrue(rejected is ReadingBackupValidator.ParseResult.Failure)
        assertTrue((rejected as ReadingBackupValidator.ParseResult.Failure).message.contains("不受支持"))
    }

    @Test
    fun duplicateBooksAndBadDatesAndBadProgressAreRejected() {
        val duplicate = backup(listOf(book("a.txt", 10, progress()), book("a.txt", 20, progress())))
        assertTrue(ReadingBackupValidator.parse(ReadingBackupExporter.toJson(duplicate), now) is ReadingBackupValidator.ParseResult.Failure)

        val badDate = backup(
            listOf(book("a.txt", 10, progress())),
            days = listOf(ReadingBackupDay("2026-02-30", 10)),
        )
        assertTrue(ReadingBackupValidator.parse(ReadingBackupExporter.toJson(badDate), now) is ReadingBackupValidator.ParseResult.Failure)

        val badProgress = backup(listOf(book("a.txt", 10, progress(1, 20).copy(percent = 101))))
        assertTrue(ReadingBackupValidator.parse(ReadingBackupExporter.toJson(badProgress), now) is ReadingBackupValidator.ParseResult.Failure)
    }

    @Test
    fun restorePlanMatchesMissingAndMismatchedBooks() {
        val source = backup(
            listOf(
                book("ok.txt", 100, progress(1, 10)),
                book("missing.txt", 200, progress(2, 20)),
                book("changed.txt", 300, progress(3, 30)),
            ),
        )
        val local = mapOf(
            "ok.txt" to LocalBookInfo("ok.txt", "TXT", 1024L, "a".repeat(64), 10),
            "changed.txt" to LocalBookInfo("changed.txt", "TXT", 2048L, "b".repeat(64), 10),
        )
        val plan = ReadingBackupImporter.plan(
            source, local, setOf("ok.txt", "changed.txt", "local-only.txt"),
            emptyList(), now,
        )
        assertEquals(1, plan.progressWrites.size)
        assertEquals("ok.txt", plan.progressWrites.single().name)
        assertEquals(2, plan.pending.size)
        assertEquals(1, plan.preview.missing)
        assertEquals(1, plan.preview.mismatch)
        assertEquals(1, plan.preview.localOnly)
        assertEquals(2, plan.pending.count { it.reason == PendingReason.MISSING || it.reason == PendingReason.MISMATCH })
    }

    @Test
    fun v1RestoreKeepsLocalProgressAndReplacesOnlyStats() {
        val legacy = backup(listOf(book("a.txt", 600)), total = 600)
            .copy(format = ReadingBackupFormat.LEGACY, backupId = null, books = listOf(book("a.txt", 600, p = null)))
        val parsed = parse(legacy)
        val store = FakeStore(mutableMapOf(
            "ch:a.txt" to 7,
            "of:a.txt" to 70,
            "pc:a.txt" to 50,
            "sec:a.txt" to 10,
            "sec_total" to 10,
            "d:$today" to 10,
            "lastbook" to "a.txt",
            "reading" to true,
        ))
        val repository = ReadingBackupRepository(store)
        val plan = ReadingBackupImporter.plan(parsed, emptyMap(), emptySet(), emptyList(), now)
        assertTrue(repository.apply(plan))
        assertEquals(7, store.snapshotValue["ch:a.txt"])
        assertEquals(50, store.snapshotValue["pc:a.txt"])
        assertEquals(600, store.snapshotValue["sec:a.txt"])
        assertEquals(600, store.snapshotValue["sec_total"])
        assertEquals("a.txt", store.snapshotValue["lastbook"])
        assertEquals(true, store.snapshotValue["reading"])
    }

    @Test
    fun v2RestoreReplacesProgressStatsAndKeepsUnrelatedSettings() {
        val source = backup(
            listOf(book("a.txt", 100, progress(3, 30)), book("b.txt", 200, progress(4, 40))),
            days = listOf(ReadingBackupDay(today, 300)),
        )
        val parsed = parse(source)
        val store = FakeStore(mutableMapOf(
            "ch:a.txt" to 7,
            "of:a.txt" to 70,
            "pc:a.txt" to 50,
            "ct:a.txt" to "旧章节",
            "t:a.txt" to 1L,
            "ch:local-only.txt" to 1,
            "sec:a.txt" to 10,
            "sec:local-only.txt" to 5,
            "sec_total" to 15,
            "d:$today" to 15,
            "lastbook" to "local-only.txt",
            "reading" to true,
            "theme" to 2,
            "bm:a.txt" to "[]",
            "pin:a.txt" to true,
            "session.pending.v1" to "[]",
            "session.settled.v1" to "[]",
        ))
        val repository = ReadingBackupRepository(store)
        val local = mapOf(
            "a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10),
            "b.txt" to LocalBookInfo("b.txt", "TXT", 1024L, "a".repeat(64), 10),
        )
        val plan = ReadingBackupImporter.plan(parsed, local, setOf("a.txt", "b.txt", "local-only.txt"), emptyList(), now)
        assertTrue(repository.apply(plan))
        assertEquals(3, store.snapshotValue["ch:a.txt"])
        assertEquals(4, store.snapshotValue["ch:b.txt"])
        assertNull(store.snapshotValue["ch:local-only.txt"])
        assertEquals(100, store.snapshotValue["sec:a.txt"])
        assertEquals(200, store.snapshotValue["sec:b.txt"])
        assertNull(store.snapshotValue["sec:local-only.txt"])
        assertEquals(300, store.snapshotValue["sec_total"])
        assertEquals("a.txt", store.snapshotValue["lastbook"])
        assertEquals(true, store.snapshotValue["reading"])
        assertEquals(2, store.snapshotValue["theme"])
        assertEquals("[]", store.snapshotValue["bm:a.txt"])
        assertEquals(true, store.snapshotValue["pin:a.txt"])
        assertNull("旧会话待结算日志必须随恢复事务清除", store.snapshotValue["session.pending.v1"])
        assertNull("旧会话幂等标记必须随恢复事务清除", store.snapshotValue["session.settled.v1"])
    }

    @Test
    fun missingBookProgressIsRetainedInPendingAndAppliedOnRepeatedRestore() {
        val source = backup(listOf(book("missing.txt", 100, progress(2, 20))))
        val parsed = parse(source)
        val store = FakeStore()
        val repository = ReadingBackupRepository(store)
        val plan = ReadingBackupImporter.plan(parsed, emptyMap(), emptySet(), emptyList(), now)
        assertTrue(repository.apply(plan))
        val pending = ReadingBackupValidator.parsePendingList(store.snapshotValue[ReadingBackupFormat.PENDING_KEY] as String?)
        assertEquals(1, pending.size)
        assertEquals("missing.txt", pending.single().name)
        assertNull(store.snapshotValue["ch:missing.txt"])

        val second = ReadingBackupImporter.plan(parsed, emptyMap(), emptySet(), repository.snapshot().pending, now + 1000)
        assertTrue(repository.apply(second))
        val pendingAgain = ReadingBackupValidator.parsePendingList(store.snapshotValue[ReadingBackupFormat.PENDING_KEY] as String?)
        assertEquals(1, pendingAgain.size)
    }

    @Test
    fun replacedFileNeverAppliesOffset() {
        val source = backup(listOf(book("same.txt", 100, progress(5, 500), size = 1024L, fingerprint = "a".repeat(64))))
        val parsed = parse(source)
        val local = mapOf("same.txt" to LocalBookInfo("same.txt", "TXT", 2048L, "c".repeat(64), 10))
        val plan = ReadingBackupImporter.plan(parsed, local, setOf("same.txt"), emptyList(), now)
        assertTrue(plan.progressWrites.isEmpty())
        assertEquals(1, plan.pending.size)
        assertEquals(PendingReason.MISMATCH, plan.pending.single().reason)
        val store = FakeStore()
        val repository = ReadingBackupRepository(store)
        assertTrue(repository.apply(plan))
        assertNull(store.snapshotValue["ch:same.txt"])
        assertEquals(100, store.snapshotValue["sec:same.txt"])
    }

    @Test
    fun failedCommitDoesNotReportSuccessAndRollsBack() {
        val source = backup(listOf(book("a.txt", 100, progress(1, 10))))
        val parsed = parse(source)
        val before = mutableMapOf<String, Any?>(
            "ch:a.txt" to 7,
            "of:a.txt" to 70,
            "pc:a.txt" to 50,
            "sec:a.txt" to 10,
            "sec_total" to 10,
            "d:$today" to 10,
            "lastbook" to "a.txt",
            "reading" to true,
        )
        val store = FakeStore(before)
        val repository = ReadingBackupRepository(store)
        val plan = ReadingBackupImporter.plan(
            parsed, mapOf("a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10)),
            setOf("a.txt"), emptyList(), now,
        )
        store.failNext = true
        assertFalse(repository.apply(plan))
        assertEquals(before, store.snapshotValue)
        assertEquals(2, store.commits)
    }

    @Test
    fun thrownCommitDoesNotReportSuccessAndRollsBack() {
        val source = backup(listOf(book("a.txt", 100, progress(1, 10))))
        val parsed = parse(source)
        val before = mutableMapOf<String, Any?>("ch:a.txt" to 7, "sec:a.txt" to 10, "sec_total" to 10)
        val store = FakeStore(before)
        val repository = ReadingBackupRepository(store)
        val plan = ReadingBackupImporter.plan(
            parsed, mapOf("a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10)),
            setOf("a.txt"), emptyList(), now,
        )
        store.throwNext = true
        assertFalse(repository.apply(plan))
        assertEquals(before, store.snapshotValue)
    }

    @Test
    fun rollbackFailureIsReportedSeparately() {
        val source = backup(listOf(book("a.txt", 100, progress(1, 10))))
        val parsed = parse(source)
        val before = mutableMapOf<String, Any?>("ch:a.txt" to 7, "sec:a.txt" to 10, "sec_total" to 10)
        val store = FakeStore(before)
        val repository = ReadingBackupRepository(store)
        val plan = ReadingBackupImporter.plan(
            parsed, mapOf("a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10)),
            setOf("a.txt"), emptyList(), now,
        )
        store.failAll = true
        assertFalse(repository.apply(plan))
        assertTrue("rollback failure must be visible to the manager", repository.lastRollbackFailed)
        assertEquals(before, store.snapshotValue)
    }

    @Test
    fun successfulRollbackClearsFailureFlag() {
        val source = backup(listOf(book("a.txt", 100, progress(1, 10))))
        val parsed = parse(source)
        val before = mutableMapOf<String, Any?>("ch:a.txt" to 7, "sec:a.txt" to 10, "sec_total" to 10)
        val store = FakeStore(before)
        val repository = ReadingBackupRepository(store)
        val plan = ReadingBackupImporter.plan(
            parsed, mapOf("a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10)),
            setOf("a.txt"), emptyList(), now,
        )
        store.failNext = true
        assertFalse(repository.apply(plan))
        assertFalse(repository.lastRollbackFailed)
        assertEquals(before, store.snapshotValue)
    }

    @Test
    fun sessionCheckpointDoesNotDoubleCountAndPreservesSubSecond() {
        var uptime = 1_000L
        var wall = 1_000L
        val clock = ReadingSessionClock({ uptime }, { wall })
        assertTrue(clock.start())
        assertFalse(clock.start())
        uptime += 61_000
        wall += 61_000
        val first = clock.checkpoint()
        assertNotNull(first)
        assertEquals(61, first!!.seconds)
        assertEquals(1_000L, first.startWallMs)
        assertNull(clock.checkpoint())
        uptime += 500
        wall += 500
        assertNull(clock.checkpoint())
        uptime += 500
        wall += 500
        val second = clock.checkpoint()
        assertNotNull(second)
        assertEquals(1, second!!.seconds)
        assertEquals(62_000L, second.startWallMs)
        val last = clock.stop()
        assertNull(last)
        assertNull(clock.checkpoint())
    }

    @Test
    fun crossMidnightSplitsByNaturalDay() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = ZonedDateTime.of(2026, 12, 9, 23, 59, 30, 0, zone).toInstant().toEpochMilli()
        val parts = ReadingDays.split(start, 120, zone)
        assertEquals(120, parts.values.sum())
        assertEquals(30, parts["2026-12-09"])
        assertEquals(90, parts["2026-12-10"])
    }

    @Test
    fun registryCheckpointsActiveSessionOnce() {
        var calls = 0
        val session = object : ReadingSessionCheckpoint {
            override fun checkpointReadingSession(): Boolean {
                calls++
                return true
            }
        }
        ReadingSessionRegistry.resetForTest()
        ReadingSessionRegistry.register(session)
        assertTrue(ReadingSessionRegistry.checkpointAll())
        assertEquals(1, calls)
        ReadingSessionRegistry.unregister(session)
        assertTrue(ReadingSessionRegistry.checkpointAll())
        assertEquals(1, calls)
        ReadingSessionRegistry.resetForTest()
    }


    @Test
    fun duplicateDatesAndDailySumOverTotalAreRejected() {
        val duplicateDates = backup(
            listOf(book("a.txt", 100, progress())),
            days = listOf(ReadingBackupDay(today, 10), ReadingBackupDay(today, 20)),
        )
        assertTrue(ReadingBackupValidator.parse(ReadingBackupExporter.toJson(duplicateDates), now) is ReadingBackupValidator.ParseResult.Failure)

        val overTotal = backup(
            listOf(book("a.txt", 100, progress())),
            days = listOf(ReadingBackupDay(today, 101)),
            total = 100,
        )
        assertTrue(ReadingBackupValidator.parse(ReadingBackupExporter.toJson(overTotal), now) is ReadingBackupValidator.ParseResult.Failure)
    }

    @Test
    fun lastBookMustReferenceABookRecord() {
        val source = backup(listOf(book("a.txt", 100, progress()))).copy(
            lastBook = ReadingBackupLastBook("missing.txt", progress()),
        )
        val result = ReadingBackupValidator.parse(ReadingBackupExporter.toJson(source), now)
        assertTrue(result is ReadingBackupValidator.ParseResult.Failure)
        assertEquals("最近阅读书籍不在书籍列表中", (result as ReadingBackupValidator.ParseResult.Failure).message)
    }

    @Test
    fun matchedBookWithoutProgressStillCountsAsMatched() {
        val source = backup(listOf(book("unread.txt", 60, p = null)))
        val local = mapOf("unread.txt" to LocalBookInfo("unread.txt", "TXT", 1024L, "a".repeat(64), 10))
        val plan = ReadingBackupImporter.plan(source, local, setOf("unread.txt"), emptyList(), now)
        assertEquals(1, plan.preview.matched)
        assertEquals(0, plan.preview.missing)
        assertTrue(plan.progressWrites.isEmpty())
    }


    @Test
    fun snapshotReadsExistingKeysAndIgnoresUnrelatedSettings() {
        val store = FakeStore(mutableMapOf(
            "ch:a.txt" to 2,
            "of:a.txt" to 200,
            "pc:a.txt" to 30,
            "ct:a.txt" to "第二章",
            "t:a.txt" to 123L,
            "sec:a.txt" to 456,
            "sec_total" to 456,
            "d:$today" to 60,
            "lastbook" to "a.txt",
            "reading" to true,
            "theme" to 3,
            "bm:a.txt" to "[]",
            "pin:a.txt" to true,
            "backup.pending.v1" to "[{\"name\":\"locked.txt\",\"format\":\"TXT\",\"sizeBytes\":10,\"progress\":{\"chapter\":1,\"offset\":2,\"percent\":3,\"chapterTitle\":\"x\",\"lastReadAt\":$now},\"reason\":\"missing\"}]",
        ))
        val snapshot = ReadingBackupRepository(store).snapshot()
        assertEquals(456, snapshot.totalSeconds)
        assertEquals(60, snapshot.days[today])
        assertEquals("a.txt", snapshot.lastBookName)
        assertTrue(snapshot.readingActive)
        val book = snapshot.books.getValue("a.txt")
        assertEquals(456, book.seconds)
        assertEquals(2, book.progress?.chapter)
        assertEquals(200, book.progress?.offset)
        assertEquals(30, book.progress?.percent)
        assertEquals("第二章", book.progress?.chapterTitle)
        assertEquals(1, snapshot.pending.size)
        assertFalse(snapshot.books.containsKey("theme"))
    }


    @Test
    fun csvExportKeepsLegacyColumns() {
        val csv = ReadingBackupExporter.csv(mapOf("2026-12-09" to 60), mapOf("a.txt" to 60), 60)
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("type,name,seconds,duration"))
        assertTrue(csv.contains("total,,60,1分"))
        assertTrue(csv.contains("day,\"2026-12-09\",60,1分"))
        assertTrue(csv.contains("book,\"a.txt\",60,1分"))
    }

    @Test
    fun v2RestoreReplacesCollectionsWhenBackupHasThem() {
        val source = backup(listOf(book("a.txt", 100))).copy(
            collections = listOf(ReadingCollection("新合集", listOf("a.txt"))),
        )
        val parsed = parse(source)
        val old = ReadingCollectionsCodec.encode(listOf(ReadingCollection("旧合集", listOf("a.txt"))))
        val store = FakeStore(mutableMapOf(
            "sec:a.txt" to 10,
            "sec_total" to 10,
            ReadingPreferenceKeys.COLLECTIONS to old,
        ))
        val local = mapOf("a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10))
        val plan = ReadingBackupImporter.plan(parsed, local, setOf("a.txt"), emptyList(), now)
        assertTrue(ReadingBackupRepository(store).apply(plan))
        val saved = ReadingCollectionsCodec.decode(store.snapshotValue[ReadingPreferenceKeys.COLLECTIONS] as? String)
        assertEquals(listOf(ReadingCollection("新合集", listOf("a.txt"))), saved)
    }

    @Test
    fun v2RestoreWithoutCollectionsKeepsLocalOnes() {
        val source = backup(listOf(book("a.txt", 100)))
        val parsed = parse(source)
        val old = ReadingCollectionsCodec.encode(listOf(ReadingCollection("旧合集", listOf("a.txt"))))
        val store = FakeStore(mutableMapOf(
            "sec:a.txt" to 10,
            "sec_total" to 10,
            ReadingPreferenceKeys.COLLECTIONS to old,
        ))
        val local = mapOf("a.txt" to LocalBookInfo("a.txt", "TXT", 1024L, "a".repeat(64), 10))
        val plan = ReadingBackupImporter.plan(parsed, local, setOf("a.txt"), emptyList(), now)
        assertTrue(ReadingBackupRepository(store).apply(plan))
        assertEquals(old, store.snapshotValue[ReadingPreferenceKeys.COLLECTIONS])
    }

    private class FakeStore(initial: Map<String, Any?> = emptyMap()) : ReadingKeyValueStore {
        val snapshotValue = LinkedHashMap(initial)
        var commits = 0
        var failNext = false
        var failAll = false
        var throwNext = false

        override fun snapshot(): Map<String, Any?> = LinkedHashMap(snapshotValue)

        override fun commit(removals: Collection<String>, puts: Map<String, Any?>): Boolean {
            commits++
            if (throwNext) {
                throwNext = false
                throw IllegalStateException("injected commit failure")
            }
            if (failAll) return false
            if (failNext) {
                failNext = false
                return false
            }
            val next = LinkedHashMap(snapshotValue)
            for (key in removals) next.remove(key)
            for ((key, value) in puts) {
                if (value == null) next.remove(key) else next[key] = value
            }
            snapshotValue.clear()
            snapshotValue.putAll(next)
            return true
        }
    }
}
