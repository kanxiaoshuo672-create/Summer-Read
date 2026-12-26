package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.reading.BookSearch
import com.dsh.watchreader.reading.TxtBook
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder

/**
 * Host-JVM 阅读性能/内存基线。
 *
 * 这里打印的是 **Host JVM** 数据，不是手表数据；Android 真机仍需用同一批
 * 样本、同一设备复测。测试只在明显失控时失败（例如 32 MiB 打开超过 60 秒），
 * 具体数值用于 9.3.2 报告的前后对比。
 */
@Category(PerformanceTest::class)
class ReadingPerformanceTest {
    @get:Rule val files = TemporaryFolder()

    private val line = "这是用于阅读性能基线的一行正文，包含中文、英文 ABC 和标点。\n"
    private val lineBytes = line.toByteArray(Charsets.UTF_8)

    @Test
    fun txtPerformanceMatrix() {
        val sizes = listOf(1_000, 100_000, 1_000_000, 10_000_000, 32 * 1024 * 1024)
        for (target in sizes) {
            val file = files.newFile("perf-$target.txt")
            writeSized(file, target)
            System.gc()
            Thread.sleep(40)
            val retainedBefore = usedHeap()
            val allocatedBefore = allocatedBytes()

            val openStarted = System.nanoTime()
            val book = TxtBook(file)
            val openMs = elapsed(openStarted)
            val openAlloc = (allocatedBytes() - allocatedBefore) / (1024.0 * 1024.0)
            val chapterStarted = System.nanoTime()
            val blocks = book.chapter(0).blocks.size
            val chapterMs = elapsed(chapterStarted)
            val countStarted = System.nanoTime()
            val chars = book.charCount()
            val countMs = elapsed(countStarted)
            val searchStarted = System.nanoTime()
            val hits = BookSearch.search(book, "性能") { Thread.currentThread().isInterrupted }
            val searchMs = elapsed(searchStarted)
            // 全文无命中的最坏路径：必须扫完所有章节，用来对比“是否复制整章”。
            val missStarted = System.nanoTime()
            val misses = BookSearch.search(book, "不存在的检索词") { Thread.currentThread().isInterrupted }
            val searchMissMs = elapsed(missStarted)
            val searchAlloc = (allocatedBytes() - allocatedBefore) / (1024.0 * 1024.0) - openAlloc

            System.gc()
            Thread.sleep(40)
            val retained = (usedHeap() - retainedBefore) / (1024.0 * 1024.0)
            val allocated = (allocatedBytes() - allocatedBefore) / (1024.0 * 1024.0)
            println(
                "PERF txt bytes=$target open_ms=$openMs chapter0_ms=$chapterMs char_count_ms=$countMs " +
                    "search_ms=$searchMs search_miss_ms=$searchMissMs open_alloc_mb=${"%.1f".format(openAlloc)} " +
                    "search_alloc_mb=${"%.1f".format(searchAlloc)} alloc_mb=${"%.1f".format(allocated)} retained_mb=${"%.1f".format(retained)} " +
                    "chapters=${book.chapterCount()} blocks=$blocks chars=$chars hits=${hits.size} misses=${misses.size}",
            )
            assertTrue("open unexpectedly slow for $target bytes", openMs < 60_000)
            assertTrue("blocks must be produced", blocks > 0)
            assertTrue("char count must be positive", chars > 0)
            assertTrue("known search term must hit", hits.isNotEmpty())
            assertTrue("missing search term must not hit", misses.isEmpty())
            book.close()
            assertEquals(0L, file.length() - target.toLong())
        }
    }

    @Test
    fun epubSpinePerformanceMatrix() {
        for (chapterCount in listOf(10, 500, 2000)) {
            val file = files.newFile("perf-$chapterCount.epub")
            writeEpub(file, chapterCount)
            System.gc()
            Thread.sleep(40)
            val retainedBefore = usedHeap()
            val allocatedBefore = allocatedBytes()
            val started = System.nanoTime()
            val book = EpubBook(file)
            val openMs = elapsed(started)
            val firstStarted = System.nanoTime()
            book.chapter(0)
            val firstMs = elapsed(firstStarted)
            val last = book.chapterCount() - 1
            val lastStarted = System.nanoTime()
            book.chapter(last)
            val lastMs = elapsed(lastStarted)
            val countStarted = System.nanoTime()
            val chars = book.charCount()
            val countMs = elapsed(countStarted)
            System.gc()
            Thread.sleep(40)
            val retained = (usedHeap() - retainedBefore) / (1024.0 * 1024.0)
            val allocated = (allocatedBytes() - allocatedBefore) / (1024.0 * 1024.0)
            println(
                "PERF epub chapters=$chapterCount open_ms=$openMs first_ms=$firstMs last_ms=$lastMs " +
                    "count_ms=$countMs alloc_mb=${"%.1f".format(allocated)} retained_mb=${"%.1f".format(retained)} chars=$chars",
            )
            assertTrue(openMs < 60_000)
            assertTrue(chars > 0)
            book.close()
        }
    }

    private fun writeSized(file: File, bytes: Int) {
        // 只写完整行，尾部用 ASCII 空格补齐；避免最后一行截断多字节字符，
        // 让 9.3.1 基线和 9.3.2 都按同一份合法 UTF-8 文本比较。
        java.io.BufferedOutputStream(FileOutputStream(file), 64 * 1024).use { output ->
            var remaining = bytes
            while (remaining >= lineBytes.size) {
                output.write(lineBytes)
                remaining -= lineBytes.size
            }
            if (remaining > 0) {
                val padding = ByteArray(remaining)
                java.util.Arrays.fill(padding, ' '.code.toByte())
                output.write(padding)
            }
        }
    }

    private fun writeEpub(file: File, chapterCount: Int) {
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry(
                "META-INF/container.xml",
                """<container><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            val manifest = StringBuilder("<package><metadata><title>性能</title></metadata><manifest>")
            val spine = StringBuilder("<spine>")
            for (index in 0 until chapterCount) {
                manifest.append("""<item id="c$index" href="c$index.xhtml" media-type="application/xhtml+xml"/>""")
                spine.append("""<itemref idref="c$index"/>""")
                entry("OPS/c$index.xhtml", "<html><body><p>第 $index 章正文，内容用于性能基线。</p></body></html>")
            }
            manifest.append("</manifest>").append(spine).append("</spine></package>")
            entry("OPS/book.opf", manifest.toString())
        }
    }

    private fun allocatedBytes(): Long {
        return try {
            // 编译期只有 android.jar，不能直接 import java.lang.management；Host JVM
            // 上通过反射取 HotSpot 的线程分配计数，取不到就退化为 0（只影响报告）。
            val factory = Class.forName("java.lang.management.ManagementFactory")
            val bean = factory.getMethod("getThreadMXBean").invoke(null)
            val iface = Class.forName("com.sun.management.ThreadMXBean")
            val current = try {
                iface.getMethod("getCurrentThreadAllocatedBytes").invoke(bean)
            } catch (_: Exception) {
                iface.getMethod("getThreadAllocatedBytes", java.lang.Long.TYPE)
                    .invoke(bean, Thread.currentThread().id)
            }
            (current as Number).toLong()
        } catch (_: Exception) {
            0L
        }
    }

    private fun usedHeap(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private fun elapsed(started: Long): Long = (System.nanoTime() - started) / 1_000_000
}
