package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.repository.ShelfBook

/**
 * 最近一次成功加载的书架快照。
 *
 * 快照只保存已经组装好的**只读**数据：书籍列表、分组、字数缓存、累计时长和
 * 合集输入。页面重新进入时先同步取出这一份状态首屏显示，再在后台重新扫描目录
 * 和阅读数据；它不替代书籍文件或 SharedPreferences，也不承担写入。
 */
internal data class LibrarySnapshot(
    val all: List<ShelfBook>,
    val groups: List<BookGroup>,
    val wordCounts: Map<String, Long>,
    val totalSeconds: Int,
    val collectionCount: Int,
    val collections: List<ReadingCollection>,
    val autoIgnored: Set<String>,
    val loadedAtMs: Long,
)

internal data class LibraryCacheStats(
    val hits: Long,
    val misses: Long,
    val stores: Long,
)

/**
 * 进程级书架快照缓存，由 AppCompositionRoot 持有。
 *
 * 页面和它的 ViewModel 会在离开书架时销毁，因此缓存不能放在 LibraryView 或
 * LibraryViewModel 内部；放到应用组合根后，同一进程内反复进出书架都能命中。
 */
internal class LibrarySnapshotCache {
    private var snapshot: LibrarySnapshot? = null
    private var hits = 0L
    private var misses = 0L
    private var stores = 0L

    /** 取快照并记录一次命中/未命中；没有快照时返回 null。 */
    @Synchronized
    fun take(): LibrarySnapshot? {
        val current = snapshot
        if (current == null) misses++ else hits++
        return current
    }

    @Synchronized
    fun store(next: LibrarySnapshot) {
        snapshot = next
        stores++
    }

    /**
     * 字数后台补齐只更新缓存里的字数，不重建行和几何；
     * 快照已被新刷新替换时返回 null，避免旧任务覆盖新结果。
     */
    @Synchronized
    fun updateWordCounts(counts: Map<String, Long>): LibrarySnapshot? {
        val current = snapshot ?: return null
        if (counts.isEmpty()) return current
        val merged = current.wordCounts + counts
        if (merged == current.wordCounts) return current
        return current.copy(wordCounts = merged).also { snapshot = it }
    }

    /** 删除/恢复备份等无法局部确认的变更后，下一次进入必须重新全量读取。 */
    @Synchronized
    fun invalidate() {
        snapshot = null
    }

    @Synchronized
    fun stats(): LibraryCacheStats = LibraryCacheStats(hits, misses, stores)
}
