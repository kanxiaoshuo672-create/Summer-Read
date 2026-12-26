package com.dsh.watchreader

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.reading.TxtBlockReader
import com.dsh.watchreader.reading.TxtBook
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import com.dsh.watchreader.reading.txt.TxtCacheConfig
import com.dsh.watchreader.reading.txt.TxtChapterCache
import com.dsh.watchreader.reading.txt.TxtUtf8Counter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStreamWriter
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 流式 TXT 普通 JVM 回归：随机读取、超长章节、缓存协作、取消与关闭；不属于性能基准。 */
class TxtStreamingRegressionTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun randomReadsMatchAcrossCheckpointsAndSurrogatePairs() {
        val text = buildString {
            append("第一章 起点\n")
            var line = 0
            while (length < 175_000) {
                when (line++ % 7) {
                    0 -> append("😀😀 emoji ")
                    1 -> append("𠮷野家 ")
                    2 -> append("中文正文，分块读取。")
                    3 -> append("ASCII abc 123 ")
                    4 -> append("𝄞 代理对 ")
                    5 -> append("\t多字节\t")
                    else -> append("混合\u00A0空白 ")
                }
                if (line % 11 == 0) append('\n')
            }
            append("\n第二章 终点\n尾章正文")
        }
        val file = files.newFile("random-checkpoints.txt")
        file.writeText(text, Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            val starts = listOf(0, 1, 2, 3, 65_530, 65_535, 65_536, 65_537, 131_070, 131_072)
            val random = Random(20261221L)
            val ranges = starts.map { it to 300 } +
                List(80) { random.nextInt(text.length) to (1 + random.nextInt(700)) }
            for ((start, maxChars) in ranges) {
                val expectedEnd = minOf(start + maxChars, text.length)
                val expected = text.substring(start, expectedEnd)
                val actual = book.readChars(start, maxChars)
                assertEquals("readChars start=$start max=$maxChars", expected, actual)
                assertFalse(actual.contains('\uFFFD'))
            }
            for (chapter in 0 until book.canonicalChapterCount()) {
                val range = book.rawRange(chapter)
                val chapterText = text.substring(range.first, range.last + 1)
                val offsets = listOf(0, 1, 65_530, 65_535, 65_536, chapterText.length / 2, chapterText.length - 1)
                for (offset in offsets) {
                    if (offset < 0 || offset >= chapterText.length) continue
                    val expected = chapterText.substring(offset, minOf(offset + 257, chapterText.length))
                    assertEquals(
                        "readChapterChars chapter=$chapter offset=$offset",
                        expected,
                        book.readChapterChars(chapter, offset, 257),
                    )
                }
                assertEquals("", book.readChapterChars(chapter, chapterText.length, 100))
            }
        }
    }

    @Test
    fun truncatedBodyThrowsAndReopenRebuildsIt() {
        val file = files.newFile("truncated-read.txt")
        file.writeText("第一章\n" + "正文".repeat(500) + "\n第二章\n结束\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            assertEquals("正文正文", book.readChapterChars(0, 4, 4))
            val body = cacheFile(file, ".body")
            assertTrue(body.length() > 20L)
            RandomAccessFile(body, "rw").use { it.setLength(8L) }
            assertThrows(IOException::class.java) { book.readChars(0, 100) }
            assertThrows(IOException::class.java) { book.readChapterChars(0, 0, 100) }
        }
        StreamingTxtBook(file).use { book ->
            assertEquals("正文正文", book.readChapterChars(0, 4, 4))
            assertEquals("结束", book.chapter(1).blocks.last().text)
        }
    }

    @Test
    fun interruptedRandomReadCancelsAndRetriesAfterClosingStream() {
        val file = files.newFile("interrupted-read.txt")
        file.writeText("第一章\n" + "正文".repeat(100) + "\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            Thread.currentThread().interrupt()
            try {
                assertThrows(CancellationException::class.java) { book.readChars(0, 32) }
                assertThrows(CancellationException::class.java) { book.readChapterChars(0, 1, 32) }
            } finally {
                Thread.interrupted()
            }
            assertEquals("正文", book.readChars(4, 2))
            assertEquals("正文正文", book.readChapterChars(0, 4, 4))
        }
    }

    @Test
    fun streamingBlockLimitMatchesLegacy() {
        val text = "第一章\n" + "字\n".repeat(Limits.MAX_CHAPTER_BLOCKS + 50)
        val file = files.newFile("block-limit.txt")
        file.writeText(text, Charsets.UTF_8)
        val legacy = TxtBook(file)
        StreamingTxtBook(file, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS }).use { streaming ->
            try {
                val old = legacy.chapter(0)
                val fresh = streaming.chapter(0)
                assertEquals(Limits.MAX_CHAPTER_BLOCKS, fresh.blocks.size)
                assertEquals(TxtBlockReader.TOO_LONG, fresh.error)
                assertEquals(old.chars, fresh.chars)
                assertEquals(old.error, fresh.error)
                assertEquals(old.blocks.map { it.text }, fresh.blocks.map { it.text })
            } finally {
                legacy.close()
            }
        }
    }




    @Test
    fun defaultTxtSplitsAtEightThousandChars() {
        val file = files.newFile("default-limit.txt")
        file.writeText("第一章\n" + "字".repeat(12_000), Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            assertEquals(2, book.chapterCount())
            val first = book.chapter(0)
            val second = book.chapter(1)
            assertEquals("第一章", first.title)
            assertEquals("第一章 第二段", second.title)
            assertEquals(Limits.TXT_CHAPTER_CHARS_DEFAULT, first.chars)
            assertEquals(4_003, second.chars)
            assertEquals(null, first.error)
            assertEquals(null, second.error)
            assertEquals(
                "第一章" + "字".repeat(12_000),
                first.blocks.joinToString("") { it.text?.toString().orEmpty() } +
                    second.blocks.joinToString("") { it.text?.toString().orEmpty() },
            )
        }
    }

    @Test
    fun changingTxtSegmentationLimitInvalidatesOldChapterCache() {
        val file = files.newFile("live-limit.txt")
        file.writeText("第一章\n" + "字".repeat(20_000), Charsets.UTF_8)
        val limit = AtomicInteger(1_000)
        StreamingTxtBook(file, chapterCharLimit = { limit.get() }).use { book ->
            val first = book.chapter(0)
            assertEquals(1_000, first.chars)
            assertEquals(null, first.error)
            assertEquals(21, book.chapterCount())
            assertTrue(book.cachedKeys().contains(0))

            limit.set(5_000)
            val second = book.chapter(0)
            assertEquals(5_000, second.chars)
            assertEquals(null, second.error)
            assertEquals(5, book.chapterCount())
            assertTrue(book.cachedKeys().contains(0))

            limit.set(8_000)
            val third = book.chapter(0)
            assertEquals(8_000, third.chars)
            assertEquals(null, third.error)
            assertEquals(3, book.chapterCount())
            assertEquals(1_000, first.chars)
        }
    }

    @Test
    fun readingEnginePassesConfiguredLimitToTxtBook() {
        val file = files.newFile("engine-limit.txt")
        file.writeText("第一章\n" + "字".repeat(8_000), Charsets.UTF_8)
        val book = ReadingEngine.open(file, chapterCharLimit = { 1_200 })
        try {
            assertEquals(7, book.chapterCount())
            val chapter = book.chapter(0)
            assertEquals(1_200, chapter.chars)
            assertEquals(null, chapter.error)
            assertEquals("第一章 第七段", book.chapterTitle(6))
            assertEquals(803, book.chapter(6).chars)
        } finally {
            book.close()
        }
    }

    @Test
    fun utf8CounterMatchesWriterForUnpairedSurrogates() {
        val cases = listOf(
            charArrayOf('\uD800'),
            charArrayOf('\uDC00'),
            charArrayOf('\uD800', '\uD800'),
            charArrayOf('\uD800', 'A'),
            charArrayOf('\uD800', '\uDC00'),
            charArrayOf('\uD800', '\uD800', '\uDC00'),
            charArrayOf('\uDC00', '\uD800', '\uDC00', '字', '\uD83D', '\uDE00'),
            charArrayOf('\uD834', '\uDD1E', 'a', '\uD83D'),
        )
        for (chars in cases) {
            val counter = TxtUtf8Counter()
            var counted = 0
            for (ch in chars) counted += counter.add(ch)
            counted += counter.finish()
            val output = ByteArrayOutputStream()
            OutputStreamWriter(output, Charsets.UTF_8).use { it.write(chars) }
            assertEquals(chars.joinToString { it.code.toString(16) }, output.size(), counted)
        }
    }

    @Test
    fun exactChapterCharLimitStaysOneSegmentWithoutWarning() {
        val head = "第一章\n"
        val body = "a".repeat(Limits.MAX_CHAPTER_CHARS - 3)
        val eofFile = files.newFile("exact-eof.txt")
        eofFile.writeText(head + body, Charsets.UTF_8)
        val blankLineFile = files.newFile("exact-blank.txt")
        blankLineFile.writeText(head + body + "\n\n", Charsets.UTF_8)
        val legacyEof = TxtBook(eofFile)
        try {
            StreamingTxtBook(eofFile, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS }).use { book ->
                assertEquals(1, book.chapterCount())
                val chapter = book.chapter(0)
                assertEquals(Limits.MAX_CHAPTER_CHARS, chapter.chars)
                assertEquals(null, chapter.error)
                assertEquals(body.length, chapter.blocks.last().text!!.length)
                assertEquals(legacyEof.chapter(0).chars, chapter.chars)
            }
            StreamingTxtBook(blankLineFile, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS }).use { book ->
                assertEquals(1, book.chapterCount())
                val chapter = book.chapter(0)
                assertEquals(Limits.MAX_CHAPTER_CHARS, chapter.chars)
                assertEquals(null, chapter.error)
            }
        } finally {
            legacyEof.close()
        }
    }

    @Test
    fun repeatedRandomReadsReleaseFileStreams() {
        val descriptorDirectory = File("/proc/self/fd")
        if (!descriptorDirectory.isDirectory) return
        val file = files.newFile("fd.txt")
        file.writeText("第一章\n" + "多字节😀正文".repeat(2_000) + "\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            repeat(20) { book.readChars(it, 32) }
            val before = descriptorDirectory.list().orEmpty().size
            repeat(400) { round ->
                assertEquals(32, book.readChars(round % 100, 32).length)
                assertTrue(book.readChapterChars(0, round % 50, 27).isNotEmpty())
            }
            val after = descriptorDirectory.list().orEmpty().size
            assertTrue("文件描述符从 $before 增加到 $after", after <= before + 8)
        }
    }

    @Test
    fun concurrentReadsAndPrefetchesStayBounded() {
        val cache = cache(radius = 1)
        val pool = Executors.newFixedThreadPool(6)
        val start = CountDownLatch(1)
        val failures = AtomicInteger()
        try {
            val futures = (0 until 6).map { worker ->
                pool.submit {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(160) { round ->
                        val key = (worker * 31 + round * 7) % 20
                        try {
                            cache.get(key) { chapter(100) }
                            if (round % 16 == 0) {
                                cache.prefetch(listOf((key + 1) % 20), { true }) { chapter(100) }
                            }
                        } catch (failure: Throwable) {
                            failures.incrementAndGet()
                            throw failure
                        }
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            assertEquals(0, failures.get())
            assertTrue(cache.cachedKeys().size <= 3)
            assertTrue(cache.cachedBytes() <= 2_000L)
        } finally {
            pool.shutdownNow()
            cache.close()
        }
        assertTrue(cache.cachedKeys().isEmpty())
    }

    @Test
    fun prefetchOutOfMemoryDoesNotFailWaitingForegroundRead() {
        val cache = cache(radius = 1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val foregroundCalls = AtomicInteger()
        try {
            cache.prefetch(listOf(0), { true }) {
                entered.countDown()
                release.await(3, TimeUnit.SECONDS)
                throw OutOfMemoryError("模拟预加载内存不足")
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val result = AtomicReference<Chapter>()
            val error = AtomicReference<Throwable>()
            val thread = Thread {
                try {
                    result.set(cache.get(0) {
                        foregroundCalls.incrementAndGet()
                        chapter(100)
                    })
                } catch (failure: Throwable) {
                    error.set(failure)
                }
            }.apply { start() }
            Thread.sleep(80)
            release.countDown()
            thread.join(3_000)
            assertEquals(null, error.get()?.message, error.get())
            assertEquals(100, result.get().chars)
            assertEquals(1, foregroundCalls.get())
        } finally {
            cache.close()
        }
    }

    @Test
    fun prefetchFailureDoesNotFailWaitingForegroundRead() {
        val cache = cache(radius = 1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val prefetchCalls = AtomicInteger()
        val foregroundCalls = AtomicInteger()
        try {
            cache.prefetch(listOf(0), { true }) {
                prefetchCalls.incrementAndGet()
                entered.countDown()
                release.await(3, TimeUnit.SECONDS)
                throw IOException("模拟预加载失败")
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val result = AtomicReference<Chapter>()
            val error = AtomicReference<Throwable>()
            val foreground = Thread {
                try {
                    result.set(cache.get(0) {
                        foregroundCalls.incrementAndGet()
                        chapter(100)
                    })
                } catch (failure: Throwable) {
                    error.set(failure)
                }
            }.apply { start() }
            Thread.sleep(80)
            release.countDown()
            foreground.join(3_000)
            assertFalse("foreground thread should finish", foreground.isAlive)
            assertEquals(null, error.get()?.message, error.get())
            assertNotNull(result.get())
            assertEquals(100, result.get().chars)
            assertEquals(1, prefetchCalls.get())
            assertEquals(1, foregroundCalls.get())
            assertEquals(100, cache.get(0) { chapter(999) }.chars)
        } finally {
            cache.close()
        }
    }

    @Test
    fun cancelledPrefetchIsRetriedByForegroundWithoutExposingCancellation() {
        val cache = cache(radius = 1)
        val entered = CountDownLatch(1)
        val foregroundCalls = AtomicInteger()
        try {
            cache.prefetch(listOf(0), { true }) {
                entered.countDown()
                Thread.sleep(5_000)
                chapter(999)
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val result = AtomicReference<Chapter>()
            val error = AtomicReference<Throwable>()
            val foreground = Thread {
                try {
                    result.set(cache.get(0) {
                        foregroundCalls.incrementAndGet()
                        chapter(100)
                    })
                } catch (failure: Throwable) {
                    error.set(failure)
                }
            }.apply { start() }
            Thread.sleep(80)
            cache.prefetch(emptyList(), { true }) { error("empty prefetch must not load") }
            foreground.join(3_000)
            assertFalse("foreground thread should finish", foreground.isAlive)
            assertEquals(null, error.get()?.message, error.get())
            assertEquals(100, result.get().chars)
            assertEquals(1, foregroundCalls.get())
        } finally {
            cache.close()
        }
    }

    @Test
    fun clearPreventsStaleLoadFromOverwritingNewCacheEntry() {
        val cache = cache(radius = 1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val oldResult = AtomicReference<Chapter>()
        try {
            val oldThread = Thread {
                oldResult.set(cache.get(0) {
                    entered.countDown()
                    release.await(3, TimeUnit.SECONDS)
                    chapter(111)
                })
            }.apply { start() }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            cache.clear()
            assertTrue(cache.cachedKeys().isEmpty())
            val fresh = cache.get(0) { chapter(222) }
            assertEquals(222, fresh.chars)
            release.countDown()
            oldThread.join(3_000)
            assertFalse(oldThread.isAlive)
            assertEquals(111, oldResult.get().chars)
            assertEquals(222, cache.get(0) { chapter(999) }.chars)
            assertTrue(cache.cachedKeys().contains(0))
        } finally {
            cache.close()
        }
    }

    @Test
    fun closeStopsPrefetchAndRejectsLateWrites() {
        val cache = cache(radius = 1)
        val entered = CountDownLatch(1)
        val finished = CountDownLatch(1)
        try {
            cache.prefetch(listOf(0), { true }) {
                entered.countDown()
                try {
                    Thread.sleep(5_000)
                } finally {
                    finished.countDown()
                }
                chapter(100)
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            cache.close()
            assertTrue("预加载线程应在关闭后退出", finished.await(2, TimeUnit.SECONDS))
            assertTrue(cache.cachedKeys().isEmpty())
            assertEquals(0L, cache.cachedBytes())
            assertThrows(IllegalStateException::class.java) { cache.get(0) { chapter(100) } }
        } finally {
            cache.close()
        }
    }

    @Test
    fun prefetchAndForegroundShareOneRead() {
        val cache = cache(radius = 1)
        val calls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            cache.prefetch(listOf(0), { true }) {
                calls.incrementAndGet()
                entered.countDown()
                release.await(3, TimeUnit.SECONDS)
                chapter(100)
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val result = AtomicReference<Chapter>()
            val thread = Thread {
                result.set(cache.get(0) {
                    calls.incrementAndGet()
                    chapter(999)
                })
            }.apply { start() }
            Thread.sleep(60)
            release.countDown()
            thread.join(3_000)
            assertEquals(100, result.get().chars)
            assertEquals(1, calls.get())
            assertEquals(100, cache.get(0) { chapter(777) }.chars)
        } finally {
            cache.close()
        }
    }

    @Test
    fun prefetchSkipsAlreadyCachedChapter() {
        val cache = cache(radius = 1)
        val prefetchCalls = AtomicInteger()
        try {
            assertEquals(100, cache.get(0) { chapter(100) }.chars)
            cache.prefetch(listOf(0), { true }) {
                prefetchCalls.incrementAndGet()
                chapter(999)
            }
            Thread.sleep(150)
            assertEquals(0, prefetchCalls.get())
            assertEquals(100, cache.get(0) { chapter(999) }.chars)
        } finally {
            cache.close()
        }
    }

    @Test
    fun byteEstimateAccountsForManySmallBlocks() {
        val cache = TxtChapterCache(
            TxtCacheConfig(
                maxEntries = 2,
                maxTotalBytes = 50_000L,
                maxChapterBytes = 50_000L,
                preloadRadius = 0,
            ),
        )
        try {
            val loaded = cache.get(0) {
                Chapter().apply {
                    chars = 500
                    title = ""
                    repeat(500) { blocks.add(Block.text("字")) }
                }
            }
            assertEquals(500, loaded.chars)
            assertTrue(cache.cachedKeys().isEmpty())
            assertTrue(TxtChapterCache.estimateBytes(0, 500L, 500) > 50_000L)
        } finally {
            cache.close()
        }
    }

    @Test
    fun totalBytesAndEntryBudgetBothHoldWhileCurrentIsProtected() {
        val cache = TxtChapterCache(
            TxtCacheConfig(
                maxEntries = 5,
                maxTotalBytes = 1_500L,
                maxChapterBytes = 1_000L,
                preloadRadius = 0,
            ),
        )
        try {
            cache.markCurrent(0)
            cache.get(0) { chapter(100) }
            cache.get(1) { chapter(100) }
            cache.get(2) { chapter(100) }
            assertTrue(cache.cachedKeys().contains(0))
            assertTrue(cache.cachedKeys().size <= 2)
            assertTrue(cache.cachedBytes() <= 1_500L)
            cache.markCurrent(2)
            cache.get(3) { chapter(100) }
            assertTrue(cache.cachedKeys().contains(2))
            assertTrue(cache.cachedKeys().size <= 2)
            assertTrue(cache.cachedBytes() <= 1_500L)
        } finally {
            cache.close()
        }
    }


    @Test
    fun prefetchDoesNotReplaceCurrentChapterProtection() {
        val cache = TxtChapterCache(
            TxtCacheConfig(
                maxEntries = 2,
                maxTotalBytes = 2_000L,
                maxChapterBytes = 1_000L,
                preloadRadius = 1,
            ),
        )
        try {
            cache.markCurrent(5)
            cache.get(5) { chapter(100) }
            cache.prefetch(listOf(2), { true }) { chapter(100) }
            awaitCached(cache, setOf(2))
            cache.get(7) { chapter(100) }
            assertTrue(cache.cachedKeys().contains(5))
            assertFalse(cache.cachedKeys().contains(2))
            assertTrue(cache.cachedKeys().size <= 2)
        } finally {
            cache.close()
        }
    }

    @Test
    fun rapidPrefetchRequestsKeepOnlyLatestWork() {
        val cache = cache(radius = 1)
        val firstEntered = CountDownLatch(1)
        val finalCalls = AtomicInteger()
        try {
            cache.prefetch(listOf(0), { true }) {
                firstEntered.countDown()
                Thread.sleep(5_000)
                chapter(50)
            }
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            repeat(40) { index ->
                cache.prefetch(listOf(100 + index), { true }) { chapter(100) }
            }
            val finalKey = 500
            cache.prefetch(listOf(finalKey), { true }) {
                finalCalls.incrementAndGet()
                chapter(100)
            }
            awaitCached(cache, setOf(finalKey))
            assertEquals(1, finalCalls.get())
            assertFalse(cache.cachedKeys().contains(0))
            assertEquals(100, cache.get(finalKey) { chapter(999) }.chars)
        } finally {
            cache.close()
        }
    }

    @Test
    fun bookCloseClearsCacheAndStopsNewChapters() {
        val file = files.newFile("close-book.txt")
        file.writeText("第一章\nA\n第二章\nB\n第三章\nC\n第四章\nD\n", Charsets.UTF_8)
        val book = StreamingTxtBook(
            file,
            TxtCacheConfig(maxEntries = 3, maxTotalBytes = 5_000L, maxChapterBytes = 3_000L, preloadRadius = 1),
        )
        assertEquals("B", book.chapter(1).blocks.last().text)
        assertTrue(book.cachedKeys().contains(1))
        book.close()
        assertTrue(book.cachedKeys().isEmpty())
        assertEquals(0L, book.cachedBytes())
        assertThrows(IllegalStateException::class.java) { book.chapter(1) }
        book.onReadingChapter(1)
        assertTrue(book.cachedKeys().isEmpty())
    }

    @Test
    fun onReadingChapterPrefetchesBothNeighbors() {
        val file = files.newFile("neighbor-prefetch.txt")
        file.writeText(
            "第一章\n甲\n第二章\n乙\n第三章\n丙\n第四章\n丁\n第五章\n戊\n",
            Charsets.UTF_8,
        )
        StreamingTxtBook(
            file,
            TxtCacheConfig(maxEntries = 4, maxTotalBytes = 10_000L, maxChapterBytes = 5_000L, preloadRadius = 1),
        ).use { book ->
            book.onReadingChapter(2)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            while (!book.cachedKeys().containsAll(setOf(1, 3)) && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertTrue("应预加载前后邻章: ${book.cachedKeys()}", book.cachedKeys().containsAll(setOf(1, 3)))
        }
    }

    @Test
    fun booksKeepSeparateCaches() {
        val firstFile = files.newFile("book-a.txt")
        val secondFile = files.newFile("book-b.txt")
        firstFile.writeText("第一章\n甲\n第二章\n乙\n", Charsets.UTF_8)
        secondFile.writeText("第一章\n丙\n第二章\n丁\n", Charsets.UTF_8)
        val first = StreamingTxtBook(firstFile)
        val second = StreamingTxtBook(secondFile)
        try {
            assertEquals("甲", first.chapter(0).blocks.last().text)
            assertEquals("丙", second.chapter(0).blocks.last().text)
            assertTrue(first.cachedKeys().contains(0))
            assertTrue(second.cachedKeys().contains(0))
            first.close()
            assertEquals("丁", second.chapter(1).blocks.last().text)
            assertTrue(second.cachedKeys().isNotEmpty())
        } finally {
            first.close()
            second.close()
        }
    }

    private fun cache(radius: Int) = TxtChapterCache(
        TxtCacheConfig(
            maxEntries = 3,
            maxTotalBytes = 2_000L,
            maxChapterBytes = 1_000L,
            preloadRadius = radius,
        ),
    )

    private fun chapter(chars: Int): Chapter = Chapter().apply {
        this.chars = chars
        blocks.add(Block.text("字".repeat(chars)))
    }

    private fun awaitCached(cache: TxtChapterCache, keys: Set<Int>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!cache.cachedKeys().containsAll(keys) && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertTrue("预加载未完成: ${cache.cachedKeys()}", cache.cachedKeys().containsAll(keys))
    }

    private fun cacheFile(source: File, suffix: String): File {
        val directory = File(source.parentFile, ".summer-read-txt")
        val file = directory.listFiles().orEmpty().firstOrNull { it.name.endsWith(suffix) }
        assertTrue("missing cache $suffix", file != null)
        return checkNotNull(file)
    }
}
