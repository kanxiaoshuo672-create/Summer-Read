package com.dsh.watchreader

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ReadingProgress
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.ui.library.ShelfLayoutCache
import com.dsh.watchreader.ui.library.ShelfMetrics
import com.dsh.watchreader.viewmodel.BookGrouping
import com.dsh.watchreader.viewmodel.ShelfRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category
import kotlin.math.roundToInt

/**
 * 书架数据组装的 Host JVM 趋势基线。
 *
 * 这里只测纯数据与几何计算，不包含 Android 绘图、SharedPreferences 加载和真实
 * 手表 I/O；设备指标必须由真机测试单独记录。阈值故意放宽，避免宿主负载波动误报。
 */
@Category(PerformanceTest::class)
class ShelfPerformanceTest {
    private val listTop = 83f
    private val listBottom = 383f

    @Test
    fun shelfAssemblyScalesToAThousandBooks() {
        for (count in listOf(50, 100, 300, 500, 1000)) {
            val books = books(count)
            val collections = listOf(
                ReadingCollection("手动合集", books.take(12).drop(2).map { it.name }),
            )

            val groupMs = medianMs(5) { BookGrouping.group(books, collections, emptySet()) }
            val groups = BookGrouping.group(books, collections, emptySet())
            val expanded = setOf("c:手动合集") +
                groups.filter { it.auto }.take(2).map { it.key }
            val rowsMs = medianMs(5) { ShelfRows.build(groups, expanded) }
            val rows = ShelfRows.build(groups, expanded)
            val heights = FloatArray(rows.size) { if (rows[it].child) 54f else 98f }
            val offsetsMs = medianMs(5) { ShelfMetrics.offsets(heights) }
            val offsets = ShelfMetrics.offsets(heights)

            val layoutCache = ShelfLayoutCache()
            val layout = layoutCache.layout(rows, 98f, 54f)
            val cachedLayoutMs = medianMs(5) { layoutCache.layout(rows, 98f, 54f) }
            val fullScan = measureFullScan(rows, offsets)
            val visibleScan = measureVisibleRange(offsets)
            val index = measureIndexAt(offsets)
            assertTrue(layout.offsets.size == rows.size + 1)
            println(
                "PERF shelf count=$count groups=${groups.size} rows=${rows.size} " +
                    "group_ms=$groupMs rows_ms=$rowsMs offsets_ms=$offsetsMs layout_cached_ms=$cachedLayoutMs " +
                    "full_scan_us=$fullScan visible_range_us=$visibleScan index_at_us=$index",
            )
            assertTrue(groups.isNotEmpty())
            assertTrue(rows.isNotEmpty())
            assertEquals(groups.size, rows.count { !it.child })
        }
    }

    private fun books(count: Int): List<ShelfBook> {
        val result = ArrayList<ShelfBook>(count)
        repeat(count) { index ->
            val name = when {
                index % 10 < 3 -> "星海${index / 6} ${(index % 6 + 1).toString().padStart(2, '0')}.epub"
                index % 10 == 9 -> "系列${index / 10} 0${index % 5 + 1}.txt"
                index % 2 == 0 -> "单本${index}号.txt"
                else -> "Book${index}x.epub"
            }
            result.add(
                ShelfBook(
                    name = name,
                    pinned = index % 37 == 0,
                    progress = ReadingProgress(index % 30, index, (index * 7) % 101, "第 ${index % 20} 章", index.toLong()),
                    seconds = index * 3,
                ),
            )
        }
        return result
    }

    private fun measureFullScan(rows: List<com.dsh.watchreader.viewmodel.ShelfRow>, offsets: FloatArray): Long {
        val iterations = 200
        val started = System.nanoTime()
        var visited = 0
        repeat(iterations) {
            for (index in rows.indices) {
                val top = listTop - 120f + offsets[index]
                val height = offsets[index + 1] - offsets[index]
                if (top + height < listTop || top > listBottom) continue
                visited++
            }
        }
        val micros = (System.nanoTime() - started) / 1_000L / iterations
        assertTrue(visited > 0)
        return micros
    }

    private fun measureVisibleRange(offsets: FloatArray): Long {
        val iterations = 2_000
        repeat(100) { ShelfMetrics.visibleRange(offsets, 120, listTop, listBottom) }
        val started = System.nanoTime()
        var visited = 0
        repeat(iterations) {
            val range = ShelfMetrics.visibleRange(offsets, 120, listTop, listBottom)
            visited += range.last - range.first + 1
        }
        val micros = (System.nanoTime() - started) / 1_000L / iterations
        assertTrue(visited > 0)
        return micros
    }

    private fun measureIndexAt(offsets: FloatArray): Long {
        val iterations = 2_000
        val started = System.nanoTime()
        var found = 0
        repeat(iterations) {
            if (ShelfMetrics.indexAt(240f, listTop, listBottom, offsets, 120) >= 0) found++
        }
        val micros = (System.nanoTime() - started) / 1_000L / iterations
        assertTrue(found > 0)
        return micros
    }

    private fun medianMs(repeats: Int, block: () -> Unit): Long {
        repeat(3) { block() }
        val values = LongArray(repeats) {
            val started = System.nanoTime()
            block()
            ((System.nanoTime() - started) / 1_000_000.0).roundToInt().toLong()
        }
        values.sort()
        return values[values.size / 2]
    }
}
