package com.dsh.watchreader.viewmodel
import com.dsh.watchreader.waitUntil


import android.graphics.Bitmap
import com.dsh.watchreader.Book
import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.reading.ReaderSessionCoordinator
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import com.dsh.watchreader.reading.ReadingSessionClock
import com.dsh.watchreader.reading.ReadingSessionRegistry
import com.dsh.watchreader.repository.BookmarkStore
import com.dsh.watchreader.repository.ReaderSettings
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ReadingSettings
import com.dsh.watchreader.repository.ReadingStateStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * ViewModel 清理时的资源所有权测试。
 *
 * 这里不启动排版（排版依赖 Android TextPaint），而是验证 ReadingViewModel 的最后
 * 保存顺序、会话结算和 BookLease 的幂等关闭；排版期间关闭的等待语义由 BookLeaseTest
 * 用可控的阻塞读取覆盖。
 */
class ReadingViewModelTest {
    @get:Rule val files = TemporaryFolder()
    private val events = Collections.synchronizedList(mutableListOf<String>())
    private lateinit var reading: FakeReading
    private lateinit var settings: FakeSettings
    private lateinit var book: FakeBook
    private lateinit var session: ReaderSessionCoordinator
    private lateinit var owner: ReaderModelStore
    private lateinit var model: ReadingViewModel

    @Before
    fun setUp() {
        ReadingSessionRegistry.resetForTest()
        val prefs = FakeSharedPreferences()
        val stores = ReaderStores.withAccess(PreferenceFiles.of(prefs))
        session = ReaderSessionCoordinator(
            "a.txt",
            stores.statistics,
            stores.sessions,
            ReadingSessionClock({ 1_000L }, { 1_000L }),
        )
        reading = FakeReading()
        settings = FakeSettings()
        book = FakeBook()
        owner = ReaderModelStore()
        model = owner.model {
            ReadingViewModel(
                reading,
                FakeBookmarks(),
                settings,
                book,
                0,
                42,
                session,
            )
        }
    }

    @After
    fun tearDown() {
        ReadingSessionRegistry.resetForTest()
    }

    @Test
    fun clearingViewModelSavesThenClosesBookExactlyOnce() {
        owner.clear()

        assertTrue("book close must complete outside the ViewModel scope", awaitClosed())
        assertEquals(1, book.closeCount.get())
        assertEquals(listOf("save:0:42:true", "close"), events)
    }

    @Test
    fun lateSaveAfterClearCannotOverwriteProgress() {
        owner.clear()
        assertTrue(awaitClosed())
        val before = events.toList()

        model.save(999, atEnd = true)
        model.saveDurable(999)

        assertEquals("closed ViewModel must ignore stale callbacks", before, events)
    }

    @Test
    fun explicitReleaseAfterClearIsIdempotent() {
        owner.clear()
        assertTrue(awaitClosed())
        runBlocking { model.releaseBook().join() }
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun savedPhysicalProgressRestoresIntoSecondSegmentAndSavesCanonicalCoordinates() {
        val file = files.newFile("segmented-restore.txt")
        file.writeText("第一章\n" + "字".repeat(10_000), Charsets.UTF_8)
        val limit = AtomicInteger(8_000)
        val sectionedBook = StreamingTxtBook(file, chapterCharLimit = { limit.get() })
        val sectionReading = FakeReading(ReadingProgress(0, 8_050, 0, "第一章", 0L))
        val bookmarks = FakeBookmarks()
        val sectionOwner = ReaderModelStore()
        val sectionModel = sectionOwner.model {
            ReadingViewModel(
                sectionReading,
                bookmarks,
                settings,
                sectionedBook,
                -1,
                0,
                newSession(file.name),
            )
        }
        try {
            assertEquals(1, sectionModel.current.chapter)
            assertEquals(50, sectionModel.current.offset)

            sectionModel.saveDurable(60)
            assertEquals("save:0:8060:true", events.last())
            assertEquals("第一章", sectionReading.titles.last())

            assertTrue(sectionModel.addBookmark(70, "摘录"))
            val bookmark = bookmarks.added.single()
            assertEquals(0, bookmark.chapter)
            assertEquals(8_070, bookmark.offset)
            assertEquals("第一章 第二段", bookmark.title)

            assertEquals(70, sectionModel.visitBookmark(0, 8_070))
            assertEquals(1, sectionModel.current.chapter)
        } finally {
            sectionOwner.clear()
            runBlocking { sectionModel.releaseBook().join() }
        }
    }

    @Test
    fun limitChangeKeepsCanonicalPositionAndRemapsBookmarkOrigin() {
        val file = files.newFile("segmented-remap.txt")
        file.writeText("第一章\n" + "字".repeat(10_000), Charsets.UTF_8)
        val limit = AtomicInteger(8_000)
        val sectionedBook = StreamingTxtBook(file, chapterCharLimit = { limit.get() })
        val sectionReading = FakeReading(ReadingProgress(0, 5_000, 0, "第一章", 0L))
        val sectionOwner = ReaderModelStore()
        val sectionModel = sectionOwner.model {
            ReadingViewModel(
                sectionReading,
                FakeBookmarks(),
                settings,
                sectionedBook,
                0,
                8_050,
                newSession(file.name),
            )
        }
        try {
            assertEquals(1, sectionModel.current.chapter)
            assertEquals(50, sectionModel.current.offset)

            limit.set(1_000)
            assertEquals(50, sectionModel.remapForLimit(50, 8_000, 1_000))
            assertEquals(8, sectionModel.current.chapter)
            assertEquals(50, sectionModel.current.offset)

            // 打开书签时的返回位置也随阈值换算，而不是留在旧分段。
            assertEquals(0, sectionModel.restoreOrigin())
            assertEquals(5, sectionModel.current.chapter)
        } finally {
            sectionOwner.clear()
            runBlocking { sectionModel.releaseBook().join() }
        }
    }

    @Test
    fun visitChapterKeepsFirstOriginAndRestoreClearsIt() {
        val localBook = FakeBook()
        val localReading = FakeReading(ReadingProgress(0, 42, 0, "", 0L))
        val localOwner = ReaderModelStore()
        val local = localOwner.model {
            ReadingViewModel(
                localReading, FakeBookmarks(), settings, localBook,
                -1, 0, newSession("a.txt"),
            )
        }
        try {
            assertEquals(42, local.current.offset)
            local.visitChapter(1)
            assertEquals(1, local.current.chapter)
            local.visitChapter(0)
            assertTrue(local.hasOrigin())
            assertEquals(0, local.current.chapter)
            assertEquals(42, local.restoreOrigin())
            assertEquals(0, local.current.chapter)
            assertFalse(local.hasOrigin())
        } finally {
            localOwner.clear()
            runBlocking { local.releaseBook().join() }
        }
    }

    @Test
    fun originExpiresAfterTwoMinutes() {
        var now = 10_000L
        val localBook = FakeBook()
        val localReading = FakeReading(ReadingProgress(0, 42, 0, "", 0L))
        val localOwner = ReaderModelStore()
        val local = localOwner.model {
            ReadingViewModel(
                localReading, FakeBookmarks(), settings, localBook,
                -1, 0, newSession("a.txt"), nowMs = { now },
            )
        }
        try {
            local.visitChapter(1)
            assertTrue(local.hasOrigin())
            now += 119_999L
            assertTrue(local.hasOrigin())
            now += 1L
            assertFalse(local.hasOrigin())
            assertEquals(local.current.offset, local.restoreOrigin())
        } finally {
            localOwner.clear()
            runBlocking { local.releaseBook().join() }
        }
    }

    @Test
    fun originRemainingTimeTracksTwoMinuteTtl() {
        var now = 10_000L
        val localBook = FakeBook()
        val localReading = FakeReading(ReadingProgress(0, 42, 0, "", 0L))
        val localOwner = ReaderModelStore()
        val local = localOwner.model {
            ReadingViewModel(
                localReading, FakeBookmarks(), settings, localBook,
                -1, 0, newSession("a.txt"), nowMs = { now },
            )
        }
        try {
            assertEquals(0L, local.originRemainingMs())
            local.visitChapter(1)
            assertEquals(120_000L, local.originRemainingMs())
            now += 45_000L
            assertEquals(75_000L, local.originRemainingMs())
            now += 75_000L
            assertEquals(0L, local.originRemainingMs())
            assertFalse(local.hasOrigin())
        } finally {
            localOwner.clear()
            runBlocking { local.releaseBook().join() }
        }
    }

    @Test
    fun oldProgressIsReanchoredByChapterTitleAfterRuleChanges() {
        val oldBook = FakeBook()
        oldBook.titles = listOf("第 1 章", "第 2 章", "第 3 章")
        val oldReading = FakeReading(ReadingProgress(0, 42, 0, "第 2 章", 0L))
        val oldOwner = ReaderModelStore()
        val restored = oldOwner.model {
            ReadingViewModel(oldReading, FakeBookmarks(), settings, oldBook, -1, 0, session)
        }
        assertEquals(1, restored.current.chapter)
        assertEquals(42, restored.current.offset)
        oldOwner.clear()
        assertTrue(awaitClosed(oldBook))
    }

    @Test
    fun bookEndPercentIsAlwaysFull() {
        book.bookPercent = 99

        assertEquals(99, model.percent(120, atEnd = false))
        assertEquals(100, model.percent(120, atEnd = true))
    }

    @Test
    fun savingAtBookEndWritesFullProgress() {
        book.bookPercent = 99

        model.save(120, atEnd = true)

        assertEquals(100, reading.percents.last())
        assertEquals("save:0:120:false", events.last())
    }

    @Test
    fun savingInsideBookKeepsCalculatedProgress() {
        book.bookPercent = 37

        model.save(120, atEnd = false)

        assertEquals(37, reading.percents.last())
    }

    @Test
    fun crownSpeedKeepsADraftUntilItIsFlushedOnce() {
        assertTrue(model.adjustRotarySpeed(1))
        assertEquals(85, model.autoSpeed())
        assertTrue("表冠调速不应逐格写盘", settings.writes.isEmpty())

        model.flushAutoSpeed()

        assertEquals(listOf(85), settings.writes)
        assertEquals(85, model.autoSpeed())

        model.flushAutoSpeed()
        assertEquals("重复 flush 不应再写", listOf(85), settings.writes)
    }

    @Test
    fun crownSpeedStopsAtTheMaximumWithoutWriting() {
        repeat(100) { model.adjustRotarySpeed(1) }

        assertEquals(400, model.autoSpeed())
        assertTrue(settings.writes.isEmpty())
    }

    @Test
    fun previewReadingDoesNotWriteProgressOrRecentBook() {
        val prefs = FakeSharedPreferences()
        val stores = ReaderStores.withAccess(PreferenceFiles.of(prefs))
        val previewSession = ReaderSessionCoordinator(
            "a.txt",
            stores.statistics,
            stores.sessions,
            ReadingSessionClock({ 1_000L }, { 1_000L }),
        )
        val previewOwner = ReaderModelStore()
        val previewBook = FakeBook()
        val previewReading = FakeReading(ReadingProgress(3, 7, 20, "第三章", 1L))
        val preview = previewOwner.model {
            ReadingViewModel(
                previewReading,
                FakeBookmarks(),
                FakeSettings(),
                previewBook,
                -1,
                0,
                previewSession,
                readOnlyProgress = true,
            )
        }

        preview.beginReading()
        preview.save(50, atEnd = false)

        assertNull("预览不得登记最近阅读书籍", stores.sessions.lastBook())
        assertTrue("预览不得写回原阅读位置", previewReading.percents.isEmpty())
        assertFalse("预览不得产生任何进度保存", events.any { it.startsWith("save:") })
        previewOwner.clear()
        assertTrue(awaitClosed(previewBook))
    }

    @Test
    fun noJumpDoesNotWriteAnExtraProgressEntry() {
        val prefs = FakeSharedPreferences()
        val stores = ReaderStores.withAccess(PreferenceFiles.of(prefs))
        val noJumpSession = ReaderSessionCoordinator(
            "a.txt",
            stores.statistics,
            stores.sessions,
            ReadingSessionClock({ 2_000L }, { 2_000L }),
        )
        val noJumpOwner = ReaderModelStore()
        val noJumpBook = FakeBook()
        noJumpOwner.model {
            ReadingViewModel(
                FakeReading(progress = ReadingProgress(3, 7, 20, "第三章", 1L)),
                FakeBookmarks(),
                FakeSettings(),
                noJumpBook,
                -1,
                0,
                noJumpSession,
            )
        }
        noJumpOwner.clear()
        assertTrue(awaitClosed(noJumpBook))
        assertFalse("initialChapter < 0 must not force a durable save", events.any { it.startsWith("save:") })
        assertEquals(1, noJumpBook.closeCount.get())
    }

    private fun newSession(bookName: String): ReaderSessionCoordinator {
        val stores = ReaderStores.withAccess(PreferenceFiles.of(FakeSharedPreferences()))
        return ReaderSessionCoordinator(
            bookName,
            stores.statistics,
            stores.sessions,
            ReadingSessionClock({ 1_000L }, { 1_000L }),
        )
    }

    private fun awaitClosed(target: FakeBook = book): Boolean {
        waitUntil("book close") { target.closed.get() }
        return target.closed.get()
    }

    private inner class FakeBook : Book {
        val closeCount = AtomicInteger()
        val closed = AtomicBoolean()
        var bookPercent = 0
        var titles: List<String> = listOf("第 1 章", "第 2 章")
        override fun title() = "测试"
        override fun author() = ""
        override fun format() = "TXT"
        override fun file() = File("a.txt")
        override fun chapterCount() = titles.size
        override fun chapterTitle(index: Int) = titles[index.coerceIn(titles.indices)]
        override fun chapter(index: Int) = Chapter()
        override fun image(path: String?, targetWidth: Int): Bitmap? = null
        override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int) = bookPercent
        override fun charCount() = 0L
        override fun close() {
            closeCount.incrementAndGet()
            closed.set(true)
            events.add("close")
        }
    }

    private inner class FakeReading(
        private val progress: ReadingProgress = ReadingProgress(0, 0, 0, "", 0L),
    ) : ReadingStateStore {
        val percents = Collections.synchronizedList(mutableListOf<Int>())
        val titles = Collections.synchronizedList(mutableListOf<String?>())
        override fun resumeBook(): String? = null
        override fun clearResume(name: String) = Unit
        override fun progress(name: String): ReadingProgress = progress
        override fun saveProgress(
            name: String,
            chapter: Int,
            offset: Int,
            percent: Int,
            title: String?,
            durable: Boolean,
        ): Boolean {
            events.add("save:$chapter:$offset:$durable")
            percents.add(percent)
            titles.add(title)
            return true
        }
        override fun bookSeconds(name: String) = 0
    }

    private class FakeBookmarks : BookmarkStore {
        val added = mutableListOf<Bookmark>()
        override fun bookmarks(name: String): List<Bookmark> = added.toList()
        override fun hasBookmark(name: String, chapter: Int, offset: Int) =
            added.any { it.chapter == chapter && kotlin.math.abs(it.offset - offset) <= 20 }
        override fun addBookmark(name: String, bookmark: Bookmark): Boolean {
            added.add(bookmark)
            return true
        }
        override fun removeBookmark(name: String, chapter: Int, offset: Int) {
            added.removeAll { it.chapter == chapter && it.offset == offset }
        }
        override fun clearBookmarks(name: String) = added.clear()
    }

    private class FakeSettings : ReaderSettings {
        val writes = mutableListOf<Int>()

        override var current = ReadingSettings(
            fontSize = 18,
            lineSpacing = 130,
            theme = 0,
            dpi = 0,
            fontFace = 0,
            cleanText = false,
            pureReading = false,
            brightness = -1,
            tapToPage = true,
            hapticsEnabled = true,
            hapticStrength = 50,
            autoSpeed = 80,
            crownSensitivity = 50,
            crownDirectionReversed = false,
            touchSensitivity = 100,
        )
        override fun setAutoSpeed(value: Int) {
            writes.add(value)
            current = current.copy(autoSpeed = value)
        }

        override fun onboardingDone() = true
        override fun finishOnboarding() = Unit
    }
}
