package com.dsh.watchreader

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.engine.ReadingEngine
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import com.dsh.watchreader.reading.txt.TxtArtifactStore
import com.dsh.watchreader.reading.txt.TxtCacheConfig
import com.dsh.watchreader.reading.txt.TxtChapterCache
import com.dsh.watchreader.reading.txt.TxtFileStamp
import com.dsh.watchreader.reading.txt.TxtBuildPhase
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TxtCacheAndFallbackTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun lruKeepsCurrentChapterAndRespectsLimits() {
        val cache = TxtChapterCache(
            TxtCacheConfig(maxEntries = 2, maxTotalBytes = 2_000L, maxChapterBytes = 1_000L, preloadRadius = 0),
        )
        try {
            cache.markCurrent(0)
            cache.get(0) { chapter(100) }
            cache.get(1) { chapter(100) }
            cache.get(2) { chapter(100) }
            assertEquals(setOf(0, 2), cache.cachedKeys())
            assertTrue(cache.cachedBytes() <= 2_000L)

            cache.markCurrent(2)
            cache.get(3) { chapter(100) }
            assertEquals(setOf(2, 3), cache.cachedKeys())
        } finally {
            cache.close()
        }
    }

    @Test
    fun oversizedChapterIsReturnedButNotCached() {
        val cache = TxtChapterCache(
            TxtCacheConfig(maxEntries = 2, maxTotalBytes = 600L, maxChapterBytes = 600L, preloadRadius = 0),
        )
        try {
            val loaded = cache.get(0) { chapter(400) }
            assertEquals(400, loaded.chars)
            assertTrue(cache.cachedKeys().isEmpty())
            assertEquals(0L, cache.cachedBytes())
        } finally {
            cache.close()
        }
    }

    @Test
    fun concurrentRequestsForOneChapterRunOnce() {
        val cache = TxtChapterCache(
            TxtCacheConfig(maxEntries = 3, maxTotalBytes = 10_000L, maxChapterBytes = 5_000L, preloadRadius = 0),
        )
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val total = AtomicInteger()
        try {
            val threads = (0 until 8).map {
                Thread {
                    val loaded = cache.get(0) {
                        calls.incrementAndGet()
                        entered.countDown()
                        release.await()
                        chapter(100)
                    }
                    total.addAndGet(loaded.chars)
                }.apply { start() }
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            Thread.sleep(60)
            release.countDown()
            for (thread in threads) thread.join(3_000)
            assertEquals(1, calls.get())
            assertEquals(800, total.get())
        } finally {
            cache.close()
        }
    }

    @Test
    fun prefetchLoadsNeighborsOnBackgroundThread() {
        val cache = TxtChapterCache(
            TxtCacheConfig(maxEntries = 3, maxTotalBytes = 10_000L, maxChapterBytes = 5_000L, preloadRadius = 1),
        )
        val calls = AtomicInteger()
        try {
            cache.markCurrent(1)
            cache.prefetch(listOf(0, 2), { true }) {
                calls.incrementAndGet()
                chapter(100)
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (calls.get() < 2 && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(2, calls.get())
            assertTrue(cache.cachedKeys().containsAll(setOf(0, 2)))
        } finally {
            cache.close()
        }
    }

    @Test
    fun fallbackSegmentsAndLargeChapterMatchLegacyContract() {
        val plain = files.newFile("plain.txt")
        plain.writeText("正文内容\n".repeat(2000), Charsets.UTF_8)
        val legacyPlain = com.dsh.watchreader.reading.TxtBook(plain)
        StreamingTxtBook(plain).use { book ->
            try {
                assertTrue(book.chapterCount() > 1)
                assertEquals("第 1 段", book.chapterTitle(0))
                assertEquals(legacyPlain.chapterCount(), book.chapterCount())
                for (index in 0 until book.chapterCount()) {
                    assertEquals(legacyPlain.chapterTitle(index), book.chapterTitle(index))
                    assertEquals(legacyPlain.chapter(index).chars, book.chapter(index).chars)
                    assertEquals(
                        legacyPlain.chapter(index).blocks.map { it.text },
                        book.chapter(index).blocks.map { it.text },
                    )
                }
                val joined = (0 until book.chapterCount()).joinToString("") { index ->
                    book.chapter(index).blocks.joinToString("") { it.text?.toString().orEmpty() }
                }
                assertEquals("正文内容".repeat(2000), joined)
            } finally {
                legacyPlain.close()
            }
        }

        val giant = files.newFile("giant.txt")
        giant.writeText("第一章\n" + "字".repeat(Limits.MAX_CHAPTER_CHARS + 1000), Charsets.UTF_8)
        val legacyGiant = com.dsh.watchreader.reading.TxtBook(giant)
        StreamingTxtBook(giant, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS }).use { book ->
            try {
                assertEquals(2, book.chapterCount())
                val chapter = book.chapter(0)
                val old = legacyGiant.chapter(0)
                assertEquals(Limits.MAX_CHAPTER_CHARS, chapter.chars)
                assertEquals(null, chapter.error)
                assertEquals(old.chars, chapter.chars)
                assertEquals(old.blocks.map { it.text }, chapter.blocks.map { it.text })
                assertEquals("字".repeat(Limits.MAX_CHAPTER_CHARS - 3), chapter.blocks.last().text)
                val rest = book.chapter(1)
                assertEquals(1_003, rest.chars)
                assertEquals("第一章 第二段", rest.title)
                assertEquals(null, rest.error)
            } finally {
                legacyGiant.close()
            }
        }
    }

    @Test
    fun interruptedChapterReadFailsAndRetries() {
        val file = files.newFile("interrupt.txt")
        file.writeText("第一章\n正文", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            Thread.currentThread().interrupt()
            try {
                assertThrows(CancellationException::class.java) { book.chapter(0) }
            } finally {
                Thread.interrupted()
            }
            assertFalse(book.cachedKeys().contains(0))
            assertEquals("正文", book.chapter(0).blocks.last().text)
        }
    }

    @Test
    fun indexRefreshesWhenSourceChangesWithoutChangingStatTimes() {
        val file = files.newFile("same-stat.txt")
        file.writeText("第一章\nAAAA\n第二章\nBBBB\n", Charsets.UTF_8)
        val mtime = file.lastModified()
        StreamingTxtBook(file).use { assertEquals(listOf("第一章", "第二章"), titles(it)) }
        file.writeText("第三章\nCCCC\n第四章\nDDDD\n", Charsets.UTF_8)
        file.setLastModified(mtime)
        StreamingTxtBook(file).use { book ->
            assertEquals(listOf("第三章", "第四章"), titles(book))
            assertEquals("CCCC", book.chapter(0).blocks.last().text)
        }
    }

    @Test
    fun readingEngineMarksCurrentAndPrefetchesNeighbors() {
        val file = files.newFile("hint.txt")
        file.writeText("第一章\nA\n第二章\nB\n第三章\nC\n第四章\nD\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            val display = ReadingEngine.readChapter(book, 1, 320, 360)
            assertEquals("B", display.blocks.last().text)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!book.cachedKeys().containsAll(setOf(0, 2)) && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
            assertTrue(book.cachedKeys().contains(1))
            assertTrue(book.cachedKeys().containsAll(setOf(0, 2)))
        }
    }

    @Test
    fun discardRemovesSidecarBodyAndIndex() {
        val file = files.newFile("discard.txt")
        file.writeText("第一章\n正文\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { }
        val directory = File(file.parentFile, ".summer-read-txt")
        assertTrue(directory.listFiles().orEmpty().any { it.name.endsWith(".body") })
        TxtArtifactStore.discard(file)
        assertTrue(directory.listFiles().orEmpty().none { it.name.endsWith(".body") || it.name.endsWith(".idx") })
    }

    @Test
    fun concurrentFirstOpenBuildsArtifactsOnce() {
        val file = files.newFile("concurrent-open.txt")
        file.writeText("第一章\n正文\n第二章\n更多正文\n", Charsets.UTF_8)
        val start = CountDownLatch(1)
        val errors = AtomicInteger()
        val threads = (0 until 4).map {
            Thread {
                start.await()
                try {
                    StreamingTxtBook(file).use { book ->
                        assertEquals("正文", book.chapter(0).blocks.last().text)
                    }
                } catch (_: Exception) {
                    errors.incrementAndGet()
                }
            }.apply { start() }
        }
        start.countDown()
        for (thread in threads) thread.join(5_000)
        assertEquals(0, errors.get())
    }

    @Test
    fun utf16BomAndNoBomBothMatchLegacy() {
        val text = "第一章\n正文一，编码测试。\n第二章\n正文二。\n"
        val variants = listOf(
            byteArrayOf(0xff.toByte(), 0xfe.toByte()) + text.toByteArray(Charsets.UTF_16LE),
            byteArrayOf(0xfe.toByte(), 0xff.toByte()) + text.toByteArray(Charsets.UTF_16BE),
            text.toByteArray(Charsets.UTF_16LE),
            text.toByteArray(Charsets.UTF_16BE),
        )
        for ((order, bytes) in variants.withIndex()) {
            val file = files.newFile("utf16-$order.txt")
            file.writeBytes(bytes)
            val legacy = com.dsh.watchreader.reading.TxtBook(file)
            StreamingTxtBook(file).use { fresh ->
                try {
                    assertEquals(legacy.chapterCount(), fresh.chapterCount())
                    for (index in 0 until legacy.chapterCount()) {
                        assertEquals(legacy.chapterTitle(index), fresh.chapterTitle(index))
                        assertEquals(legacy.chapter(index).blocks.map { it.text }, fresh.chapter(index).blocks.map { it.text })
                    }
                } finally {
                    legacy.close()
                }
            }
        }
    }

    @Test
    fun mismatchedBodyAndIndexGenerationAreRejectedAndRebuilt() {
        val file = files.newFile("version-pair.txt")
        file.writeText("第一章\nAAAA\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            assertEquals("AAAA", book.chapter(0).blocks.last().text)
        }
        val firstBody = generationFiles(file).first().second.readBytes()

        file.writeText("第一章\nBBBB\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            assertEquals("BBBB", book.chapter(0).blocks.last().text)
        }
        val secondPair = generationFiles(file).first()
        // Same byte length, different content: only the stored sample can reveal
        // that this body does not belong to the generation's index.
        secondPair.second.writeBytes(firstBody)

        StreamingTxtBook(file).use { book ->
            assertEquals("BBBB", book.chapter(0).blocks.last().text)
        }
        assertTrue(generationFiles(file).isNotEmpty())
    }

    @Test
    fun failedIndexPublicationLeavesTheOldPairUsable() {
        val file = files.newFile("publish-failure.txt")
        file.writeText("第一章\n旧正文\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { }
        val oldPair = generationFiles(file).first()
        val oldBody = oldPair.second.readBytes()
        val oldIndex = oldPair.first.readBytes()

        assertThrows(IOException::class.java) {
            TxtArtifactStore.loadForTest(file, { phase ->
                if (phase == TxtBuildPhase.BODY) throw IOException("simulated index publish failure")
            }, forceRebuild = true)
        }
        assertTrue("old body must survive failed publication", oldPair.second.isFile)
        assertTrue("old index must survive failed publication", oldPair.first.isFile)
        assertArrayEquals(oldBody, oldPair.second.readBytes())
        assertArrayEquals(oldIndex, oldPair.first.readBytes())

        val loaded = TxtArtifactStore.load(file)
        assertArrayEquals(oldBody, loaded.body.readBytes())
        StreamingTxtBook(file).use { book ->
            assertEquals("旧正文", book.chapter(0).blocks.last().text)
        }
    }

    @Test
    fun corruptedOrMissingCacheFilesAreRebuilt() {
        val file = files.newFile("damaged-cache.txt")
        file.writeText("第一章\n缓存正文\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { }

        val bodyMissing = generationFiles(file).first()
        assertTrue(bodyMissing.second.delete())
        StreamingTxtBook(file).use { book ->
            assertEquals("缓存正文", book.chapter(0).blocks.last().text)
        }

        val indexCorrupt = generationFiles(file).first()
        indexCorrupt.first.writeText("not a txt index")
        StreamingTxtBook(file).use { book ->
            assertEquals("缓存正文", book.chapter(0).blocks.last().text)
        }

        val third = generationFiles(file).first()
        third.second.writeBytes(ByteArray(0))
        StreamingTxtBook(file).use { book ->
            assertEquals("缓存正文", book.chapter(0).blocks.last().text)
        }
    }

    @Test
    fun oldChapterRuleIndexVersionIsRebuilt() {
        val file = files.newFile("old-rules-index.txt")
        file.writeText("第 1 章 旧规则缓存\n正文\n", Charsets.UTF_8)
        StreamingTxtBook(file).use { book ->
            assertEquals("第 1 章 旧规则缓存", book.chapterTitle(0))
        }
        val oldPair = generationFiles(file).first()
        val oldGeneration = oldPair.first.name
        val bytes = oldPair.first.readBytes()
        // 只改索引头部的版本号，不重新计算 CRC；v3 索引必须被拒绝并重建。
        bytes[7] = 3
        oldPair.first.writeBytes(bytes)

        StreamingTxtBook(file).use { book ->
            assertEquals("第 1 章 旧规则缓存", book.chapterTitle(0))
        }
        val newPair = generationFiles(file).first()
        assertTrue("旧版本索引应被新版本替换", newPair.first.name != oldGeneration)
        assertEquals(4, newPair.first.readBytes()[7].toInt() and 0xff)
    }

    @Test
    fun sourceChangeBetweenDetectionAndNormalizationIsRebuiltSafely() {
        val file = files.newFile("changed-during-build.txt")
        file.writeText("第一章\nold content\n", Charsets.UTF_8)
        val replacement = "第一章\n" + "替换后的中文正文。\n".repeat(200)
        val replacementBytes = replacement.toByteArray(Charset.forName("GB18030"))
        val mutated = java.util.concurrent.atomic.AtomicBoolean(false)
        TxtArtifactStore.loadForTest(
            file,
            buildHook = { phase ->
                if (phase == TxtBuildPhase.SOURCE_DETECTED && mutated.compareAndSet(false, true)) {
                    file.writeBytes(replacementBytes)
                }
            },
            forceRebuild = true,
        )
        StreamingTxtBook(file).use { book ->
            assertEquals("GB18030", book.charsetName())
            assertEquals("替换后的中文正文。", book.chapter(0).blocks.last().text)
        }
    }

    @Test
    fun warmOpenDoesNotRecomputeTheFullFileHash() {
        val file = files.newFile("large-warm-open.txt")
        file.writeText("第一章\n" + "正文".repeat(50_000), Charsets.UTF_8)
        StreamingTxtBook(file).use { }
        val before = TxtFileStamp.fullHashCalls.get()

        StreamingTxtBook(file).use { book ->
            assertEquals("第一章", book.chapter(0).blocks.first().text)
        }
        assertEquals("warm cache hit must not hash the source", before, TxtFileStamp.fullHashCalls.get())
    }

    private fun generationFiles(file: File): List<Pair<File, File>> {
        val directory = File(file.parentFile, ".summer-read-txt")
        return directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".idx") }
            .mapNotNull { index ->
                val body = File(directory, index.name.removeSuffix(".idx") + ".body")
                if (body.isFile) index to body else null
            }
            .sortedByDescending { pair ->
                pair.first.name.substringAfterLast("-g").removeSuffix(".idx").toLongOrNull() ?: -1L
            }
    }

    private fun chapter(chars: Int): Chapter = Chapter().apply {
        this.chars = chars
        blocks.add(Block.text("字".repeat(chars)))
    }

    private fun titles(book: Book): List<String> = (0 until book.chapterCount()).map(book::chapterTitle)
}
