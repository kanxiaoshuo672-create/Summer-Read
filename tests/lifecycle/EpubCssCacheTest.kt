package com.dsh.watchreader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpubCssCacheTest {
    private data class Sheet(val bytes: Int, val rules: Int)

    private fun cache(
        maxEntries: Int = 2,
        maxBytes: Int = 100,
        maxRules: Int = 10,
        maxSheetBytes: Int = 200,
    ) = EpubCssCache<String, Sheet>(maxEntries, maxBytes, maxRules, maxSheetBytes, Sheet::bytes, Sheet::rules)

    @Test fun cachesNormalSheetsAndKeepsNewestEntry() {
        val cache = cache()
        cache.putIfCacheable("a.css", Sheet(10, 1), 10)
        cache.putIfCacheable("b.css", Sheet(10, 1), 10)
        assertEquals(Sheet(10, 1), cache["a.css"])
        assertEquals(Sheet(10, 1), cache["b.css"])
    }

    @Test fun evictsLeastRecentlyUsedWhenEntryBytesOrRulesExceeded() {
        val byEntries = cache(maxEntries = 1)
        byEntries.putIfCacheable("a.css", Sheet(10, 1), 10)
        byEntries.putIfCacheable("b.css", Sheet(10, 1), 10)
        assertNull("entry limit must evict the oldest sheet", byEntries["a.css"])
        assertEquals(1, byEntries["b.css"]?.rules)

        val byBytes = cache(maxBytes = 20)
        byBytes.putIfCacheable("a.css", Sheet(15, 1), 15)
        byBytes.putIfCacheable("b.css", Sheet(10, 1), 10)
        assertNull("byte budget must evict the oldest sheet", byBytes["a.css"])

        val byRules = cache(maxRules = 3)
        byRules.putIfCacheable("a.css", Sheet(5, 2), 5)
        byRules.putIfCacheable("b.css", Sheet(5, 2), 5)
        assertNull("rule budget must evict the oldest sheet", byRules["a.css"])
    }

    @Test fun oversizedSheetIsReturnedButNeverCached() {
        val cache = cache(maxSheetBytes = 16)
        val big = Sheet(1024, 40)
        assertEquals(big, cache.putIfCacheable("big.css", big, 1024))
        assertNull("oversized stylesheet must not occupy the cache", cache["big.css"])
    }

    @Test fun clearReleasesBudgetForFutureEntries() {
        val cache = cache(maxEntries = 1, maxBytes = 20)
        cache.putIfCacheable("a.css", Sheet(15, 1), 15)
        cache.clear()
        cache.putIfCacheable("b.css", Sheet(15, 1), 15)
        assertEquals(1, cache["b.css"]?.rules)
    }
}
