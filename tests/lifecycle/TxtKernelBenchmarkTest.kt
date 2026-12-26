package com.dsh.watchreader

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import com.dsh.watchreader.reading.txt.TxtCacheConfig
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder

/**
 * 主机 JVM 上的 TXT 内核分项计时，用于优化前后同机对比。
 *
 * 计时包含首次构建规范化正文/索引、缓存冷读、缓存热读、检查点随机读和预加载。
 * 这些数字不是手表真机结果；真机仍需同一批样本复测。
 */
@Category(PerformanceTest::class)
class TxtKernelBenchmarkTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun reportsStageTimingsAndCacheEstimate() {
        val file = files.newFile("benchmark.txt")
        val text = benchmarkText()
        file.writeText(text, Charsets.UTF_8)
        val longBodyStart = "第一章\n".length

        val coldStarted = System.nanoTime()
        val cold = StreamingTxtBook(file, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS })
        val coldOpenMs = elapsedMs(coldStarted)
        val coldChapterStarted = System.nanoTime()
        val longChapter = cold.chapter(0)
        val coldChapterMs = elapsedMs(coldChapterStarted)
        assertEquals("第一章 长章节".length + 150_000, longChapter.chars)
        cold.close()

        val warmStarted = System.nanoTime()
        val warm = StreamingTxtBook(file, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS })
        val warmOpenMs = elapsedMs(warmStarted)
        try {
            val checkpointStarted = System.nanoTime()
            val range = warm.readChars(longBodyStart + 100_000, 4_096)
            val checkpointMs = elapsedMs(checkpointStarted)
            assertEquals(text.substring(longBodyStart + 100_000, longBodyStart + 104_096), range)
            val starts = IntArray(200) { round -> longBodyStart + 1_000 + round * 173 }
            assertEquals(text.substring(starts[0], starts[0] + 1_024), warm.readChars(starts[0], 1_024))
            val repeatStarted = System.nanoTime()
            var readCharsSink = 0
            for (start in starts) readCharsSink += warm.readChars(start, 1_024).length
            val checkpointRepeatUs = elapsedUs(repeatStarted) / starts.size
            assertEquals(starts.size * 1_024, readCharsSink)

            val firstChapterStarted = System.nanoTime()
            val firstChapter = warm.chapter(100)
            val firstChapterMs = elapsedMs(firstChapterStarted)
            assertTrue(firstChapter.chars > 0)

            val cachedChapterStarted = System.nanoTime()
            val cachedChapter = warm.chapter(100)
            val cachedChapterMs = elapsedMs(cachedChapterStarted)
            assertEquals(firstChapter.chars, cachedChapter.chars)

            val jumpLastStarted = System.nanoTime()
            val last = warm.chapter(warm.chapterCount() - 1)
            val jumpLastMs = elapsedMs(jumpLastStarted)
            assertTrue(last.chars > 0)
            val jumpFirstStarted = System.nanoTime()
            warm.chapter(0)
            val jumpFirstMs = elapsedMs(jumpFirstStarted)

            val preloadStarted = System.nanoTime()
            warm.onReadingChapter(200)
            awaitCached(warm, setOf(199, 201))
            val preloadMs = elapsedMs(preloadStarted)

            println(
                "PERF9 kind=stage cold_open_ms=$coldOpenMs cold_long_chapter_ms=$coldChapterMs " +
                    "warm_open_ms=$warmOpenMs checkpoint_4k_ms=$checkpointMs " +
                    "checkpoint_4k_avg_us=$checkpointRepeatUs " +
                    "uncached_chapter_ms=$firstChapterMs cached_chapter_ms=$cachedChapterMs " +
                    "jump_last_ms=$jumpLastMs jump_first_ms=$jumpFirstMs preload_neighbors_ms=$preloadMs " +
                    "cached_entries=${warm.cachedKeys().size} cached_estimate_bytes=${warm.cachedBytes()}",
            )
        } finally {
            warm.close()
        }

        val hitBook = StreamingTxtBook(
            file,
            TxtCacheConfig(
                maxEntries = 3,
                maxTotalBytes = 2L * 1024L * 1024L,
                maxChapterBytes = 720L * 1024L,
                preloadRadius = 0,
            ),
            chapterCharLimit = { Limits.MAX_CHAPTER_CHARS },
        )
        var hits = 0
        var misses = 0
        val sequentialStarted = System.nanoTime()
        try {
            val order = (0 until 120) + (119 downTo 0) + (10 until 110) + (109 downTo 10)
            for (index in order) {
                val cached = hitBook.cachedKeys().contains(index)
                if (cached) hits++ else misses++
                hitBook.chapter(index)
                assertTrue(hitBook.cachedKeys().isNotEmpty())
            }
            val sequentialMs = elapsedMs(sequentialStarted)
            val entries = hitBook.cachedKeys().size
            val bytes = hitBook.cachedBytes()
            assertTrue(entries <= 3)
            assertTrue(bytes <= 2L * 1024L * 1024L)
            hitBook.chapter(110)
            val hitStarted = System.nanoTime()
            repeat(500) { hitBook.chapter(110) }
            val cacheHitUs = elapsedUs(hitStarted) / 500
            println(
                "PERF9 kind=cache sequential_reads=${order.size} hits=$hits misses=$misses " +
                    "hit_rate=${"%.1f".format(if (hits + misses == 0) 0.0 else hits * 100.0 / (hits + misses))}% " +
                    "sequential_ms=$sequentialMs cache_hit_avg_us=$cacheHitUs " +
                    "cached_entries=$entries cached_estimate_bytes=$bytes",
            )
        } finally {
            hitBook.close()
        }

        val preloadStarted = System.nanoTime()
        var preloadHits = 0
        var preloadMisses = 0
        StreamingTxtBook(file, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS }).use { preloadBook ->
            for (index in 1 until 160) {
                if (preloadBook.cachedKeys().contains(index)) preloadHits++ else preloadMisses++
                preloadBook.onReadingChapter(index)
                preloadBook.chapter(index)
                awaitCached(preloadBook, setOf(index + 1))
            }
            println(
                "PERF9 kind=preload sequential_pages=159 hits=$preloadHits misses=$preloadMisses " +
                    "hit_rate=${"%.1f".format(preloadHits * 100.0 / (preloadHits + preloadMisses))}% " +
                    "total_ms=${elapsedMs(preloadStarted)} cached_entries=${preloadBook.cachedKeys().size} " +
                    "cached_estimate_bytes=${preloadBook.cachedBytes()}",
            )
        }
    }

    private fun benchmarkText(): String = buildString {
        append("第一章 长章节\n")
        append("字".repeat(150_000))
        append('\n')
        for (chapter in 2..420) {
            append("第${chapter}章 基准章节\n")
            repeat(100) { line ->
                append("这是第${chapter}章第${line}行正文，包含中文、英文 ABC 和标点，用来测试顺序读取。")
                append('\n')
            }
        }
    }

    private fun awaitCached(book: StreamingTxtBook, keys: Set<Int>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!book.cachedKeys().containsAll(keys) && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertTrue("预加载未完成: ${book.cachedKeys()}", book.cachedKeys().containsAll(keys))
    }

    private fun elapsedMs(started: Long): Long = (System.nanoTime() - started) / 1_000_000L

    private fun elapsedUs(started: Long): Long = (System.nanoTime() - started) / 1_000L
}
