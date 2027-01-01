package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.repository.BookCatalog
import com.dsh.watchreader.repository.ReadingCollectionSource
import com.dsh.watchreader.repository.ReadingStatisticsSource
import com.dsh.watchreader.repository.ShelfPreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** 一次书架刷新使用的排序设置；由宿主在刷新时读取，设置变化无需重建 ViewModel。 */
internal data class ShelfSortSettings(
    val enabled: Boolean,
    val mode: ShelfSortMode,
    val recentBook: String?,
)

internal data class ShelfLoadTimings(
    val catalogMs: Long,
    val directoryMs: Long,
    val metadataMs: Long,
    val wordCountMs: Long,
    val orderMs: Long,
    val groupMs: Long,
    val totalMs: Long,
)

/**
 * 书架数据加载用例：一次目录扫描、一次批量元数据读取，再完成排序、分组和统计汇总。
 *
 * 只负责“数据 -> 只读快照”，不修改页面状态、不触碰缓存和协程生命周期。页面
 * ViewModel 负责取消、generation 校验和发布，避免快速切页时旧结果覆盖新状态。
 */
internal class ShelfCatalogLoader(
    private val catalog: BookCatalog,
    private val shelf: ShelfPreferencesStore,
    private val stats: ReadingStatisticsSource,
    private val collections: ReadingCollectionSource,
) {
    data class Result(val snapshot: LibrarySnapshot, val timings: ShelfLoadTimings)

    fun load(sort: ShelfSortSettings): Result {
        val totalStarted = System.nanoTime()
        val catalogStarted = System.nanoTime()
        val data = catalog.shelfSnapshot()
        val catalogMs = elapsedMs(catalogStarted)

        val orderStarted = System.nanoTime()
        val order = shelf.shelfOrder
        val all = orderShelfBooks(data.books, order, sort.recentBook, if (sort.enabled) sort.mode else null)
        val present = all.mapTo(linkedSetOf()) { it.name }
        val known = order.toHashSet()
        val updatedOrder = order.filter { it in present } + present.filter { it !in known }
        if (updatedOrder != order) shelf.shelfOrder = updatedOrder
        val orderMs = elapsedMs(orderStarted)

        val groupStarted = System.nanoTime()
        val collectionSnapshot = collections.snapshot()
        val groups = BookGrouping.group(all, collectionSnapshot.collections, collectionSnapshot.autoIgnored)
        val totalSeconds = stats.totalSeconds()
        val groupMs = elapsedMs(groupStarted)
        return Result(
            snapshot = LibrarySnapshot(
                all = all,
                groups = groups,
                wordCounts = data.wordCounts,
                totalSeconds = totalSeconds,
                collectionCount = groups.count { it.foldable },
                collections = collectionSnapshot.collections,
                autoIgnored = collectionSnapshot.autoIgnored,
                loadedAtMs = System.currentTimeMillis(),
            ),
            timings = ShelfLoadTimings(
                catalogMs = catalogMs,
                directoryMs = data.directoryMs,
                metadataMs = data.metadataMs,
                wordCountMs = data.wordCountMs,
                orderMs = orderMs,
                groupMs = groupMs,
                totalMs = elapsedMs(totalStarted),
            ),
        )
    }

    private fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000L
}

/**
 * 后台补齐书架缺失字数的用例。
 *
 * 按批回调，避免每算完一本就重建一次书架布局；每本限时，超时或取消不会把
 * 旧任务的半成品发布出去。调用方负责取消旧任务并校验 `allNames`。
 */
internal class ShelfWordCountLoader(private val catalog: BookCatalog) {
    suspend fun load(missing: List<String>, onBatch: suspend (Map<String, Long>) -> Unit) {
        if (missing.isEmpty()) return
        val batch = HashMap<String, Long>(WORD_COUNT_BATCH)
        try {
            for (name in missing) {
                val counted = try {
                    withTimeoutOrNull(WORD_COUNT_TIMEOUT_MS) {
                        catalog.countWordsSuspend(name)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
                if (counted == null) continue
                batch[name] = counted
                if (batch.size >= WORD_COUNT_BATCH) flush(batch, onBatch)
            }
        } finally {
            if (currentCoroutineContext().isActive) flush(batch, onBatch)
        }
    }

    private suspend fun flush(batch: HashMap<String, Long>, onBatch: suspend (Map<String, Long>) -> Unit) {
        if (batch.isEmpty()) return
        val snapshot = HashMap(batch)
        batch.clear()
        onBatch(snapshot)
    }

    private companion object {
        const val WORD_COUNT_TIMEOUT_MS = 20_000L
        const val WORD_COUNT_BATCH = 4
    }
}
