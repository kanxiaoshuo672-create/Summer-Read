package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.data.preferences.DayBookReading
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingRecordFilterTest {
    @Test
    fun sameNameRecordsOnlyKeepCurrentBookIdentity() {
        val records = listOf(
            DayBookReading("2026-12-09", "same.epub", 10, 1, "id-current"),
            DayBookReading("2026-12-09", "same.epub", 20, 1, "id-old"),
        )
        val filtered = filterReadingDays(records, setOf("same.epub"), setOf("id-current"))
        assertEquals(listOf("id-current"), filtered.map { it.bookId })
    }

    @Test
    fun legacyRecordsWithoutIdentityStillMatchByName() {
        val records = listOf(
            DayBookReading("2026-12-09", "old.txt", 10, 1, ""),
            DayBookReading("2026-12-09", "other.txt", 20, 1, ""),
        )
        val filtered = filterReadingDays(records, setOf("old.txt"), emptySet())
        assertEquals(listOf("old.txt"), filtered.map { it.book })
    }
}
