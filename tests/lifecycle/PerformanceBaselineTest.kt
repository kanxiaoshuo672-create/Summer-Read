package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.reading.TxtBook
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder

/**
 * Host-JVM 基线，只用于记录趋势，不代表手表帧率/Bitmap 内存。
 *
 * 阈值故意放得很宽，避免在 CI/宿主负载波动时误报；真实设备指标必须用
 * tests/androidTest 在手表上执行，不能拿本测试替代。
 */
@Category(PerformanceTest::class)
class PerformanceBaselineTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun largeTxtOpenAndCharCountBaseline() {
        val file = files.newFile("large.txt")
        val line = "这是用于基线测试的一行正文，包含中文与标点。\n"
        FileOutputStream(file).use { output ->
            output.write("正文开始\n".toByteArray(Charsets.UTF_8))
            repeat(180_000) { output.write(line.toByteArray(Charsets.UTF_8)) }
        }
        val started = System.nanoTime()
        val book = TxtBook(file)
        val openMs = elapsedMs(started)
        val chapterStarted = System.nanoTime()
        val blocks = book.chapter(0).blocks.size
        val chapterMs = elapsedMs(chapterStarted)
        val countStarted = System.nanoTime()
        val chars = book.charCount()
        val countMs = elapsedMs(countStarted)
        book.close()
        println("PERF txt_bytes=${file.length()} open_ms=$openMs chapter0_ms=$chapterMs char_count_ms=$countMs chars=$chars blocks=$blocks")
        assertTrue(chars > 0)
        assertTrue(blocks > 0)
        assertTrue("host baseline unexpectedly slow", openMs + chapterMs + countMs < 60_000)
    }

    @Test
    fun epubPackageOpenBaseline() {
        val file = files.newFile("many-spine.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("mimetype", "application/epub+zip")
            entry(
                "META-INF/container.xml",
                """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""",
            )
            val manifest = StringBuilder("<package><metadata><title>Baseline</title></metadata><manifest>")
            val spine = StringBuilder("<spine>")
            repeat(200) { index ->
                manifest.append("""<item id="c$index" href="ch$index.xhtml" media-type="application/xhtml+xml"/>""")
                spine.append("""<itemref idref="c$index"/>""")
                entry("OPS/ch$index.xhtml", "<html><body><p>chapter $index</p></body></html>")
            }
            manifest.append("</manifest>").append(spine).append("</spine></package>")
            entry("OPS/book.opf", manifest.toString())
        }
        val started = System.nanoTime()
        val book = EpubBook(file)
        val openMs = elapsedMs(started)
        val count = book.chapterCount()
        book.close()
        println("PERF epub_bytes=${file.length()} open_ms=$openMs chapters=$count")
        assertTrue(count == 200)
        assertTrue("host baseline unexpectedly slow", openMs < 60_000)
    }

    private fun elapsedMs(startedNanos: Long): Long =
        (System.nanoTime() - startedNanos) / 1_000_000L
}
