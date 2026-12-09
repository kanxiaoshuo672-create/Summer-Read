package com.dsh.watchreader.epub

/** Bounded LRU for parsed EPUB stylesheet rules; cache admission never truncates source. */
internal class EpubCssCache<K, V>(
    private val maxEntries: Int,
    private val maxBytes: Int,
    private val maxRules: Int,
    private val maxSheetBytes: Int,
    private val byteSize: (V) -> Int,
    private val ruleCount: (V) -> Int,
) {
    private val values = LinkedHashMap<K, V>(8, .75f, true)
    private var bytes = 0
    private var rules = 0

    operator fun get(key: K): V? = values[key]

    fun putIfCacheable(key: K, value: V, sourceBytes: Int): V {
        if (sourceBytes > maxSheetBytes || ruleCount(value) > maxRules) return value
        values.remove(key)?.let(::removeMetrics)
        while (values.isNotEmpty() && (values.size >= maxEntries || bytes + sourceBytes > maxBytes || rules + ruleCount(value) > maxRules)) {
            val eldest = values.entries.iterator().next()
            removeMetrics(eldest.value)
            values.remove(eldest.key)
        }
        values[key] = value
        bytes += byteSize(value)
        rules += ruleCount(value)
        return value
    }

    fun clear() {
        values.clear()
        bytes = 0
        rules = 0
    }

    private fun removeMetrics(value: V) {
        bytes -= byteSize(value)
        rules -= ruleCount(value)
    }
}
