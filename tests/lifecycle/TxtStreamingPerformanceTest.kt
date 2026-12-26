package com.dsh.watchreader

import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.reading.txt.StreamingTxtBook
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder

/**
 * Host-JVM 流式 TXT 基线。
 *
 * 这里只记录宿主 JVM 的打开/跳章耗时与 GC 后堆占用，不是手表真机结论。
 * 真机还需要用同一批 32 MiB 样本在目标设备复测。
 */
@Category(PerformanceTest::class)
class TxtStreamingPerformanceTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun largeTxtStreamsAndReopensConsistently() {
        val file = files.newFile("stream-32m.txt")
        writeLarge(file, 32 * 1024 * 1024)

        System.gc()
        Thread.sleep(80)
        val before = usedHeap()
        val started = System.nanoTime()
        val first = StreamingTxtBook(file, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS })
        val openMs = elapsedMs(started)
        val firstCount = first.chapterCount()
        val startedChapter = System.nanoTime()
        val blocks = first.chapter(firstCount - 1).blocks.size
        val lastChapterMs = elapsedMs(startedChapter)
        val chars = first.charCount()
        System.gc()
        Thread.sleep(80)
        val retained = usedHeap() - before
        first.close()
        println(
            "PERF stream_txt bytes=${file.length()} open_ms=$openMs chapters=$firstCount last_chapter_ms=$lastChapterMs " +
                "chars=$chars blocks=$blocks retained_mb=${"%.1f".format(retained / (1024.0 * 1024.0))}",
        )
        assertTrue(openMs < 60_000)
        assertTrue(lastChapterMs < 60_000)
        assertTrue(firstCount > 1)
        assertTrue(chars > 0)
        assertTrue(blocks > 0)

        System.gc()
        Thread.sleep(80)
        val reopenStarted = System.nanoTime()
        val second = StreamingTxtBook(file, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS })
        val reopenMs = elapsedMs(reopenStarted)
        second.chapter(second.chapterCount() - 1)
        println("PERF stream_txt_reopen open_ms=$reopenMs chapters=${second.chapterCount()}")
        assertEquals(firstCount, second.chapterCount())
        second.close()
    }

    private fun writeLarge(file: File, target: Long) {
        val body = "这是用于流式 TXT 索引的正文行，包含中文、英文 ABC 和标点。\n".toByteArray(Charsets.UTF_8)
        BufferedOutputStream(FileOutputStream(file), 64 * 1024).use { output ->
            var written = 0L
            var chapter = 1
            while (written + body.size < target) {
                val bytes = "第${chapter}章 流式章节标题\n".toByteArray(Charsets.UTF_8)
                output.write(bytes)
                written += bytes.size
                var lines = 0
                while (lines < 2000 && written + body.size < target) {
                    output.write(body)
                    written += body.size
                    lines++
                }
                chapter++
            }
            if (written < target) {
                val padding = ByteArray((target - written).toInt())
                java.util.Arrays.fill(padding, ' '.code.toByte())
                output.write(padding)
            }
        }
    }

    private fun usedHeap(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private fun elapsedMs(started: Long): Long = (System.nanoTime() - started) / 1_000_000L
}
