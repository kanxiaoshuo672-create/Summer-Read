package com.dsh.watchreader.data

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingDaysTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun at(date: String): Long =
        LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli()

    @Test
    fun weekOffsetMovesKeysAcrossWeekBoundaries() {
        val sunday = at("2026-12-13")
        assertArrayEquals(
            arrayOf("2026-12-07", "2026-12-08", "2026-12-09", "2026-12-10", "2026-12-11", "2026-12-12", "2026-12-13"),
            ReadingDays.weekKeys(0, sunday, zone),
        )
        assertArrayEquals(
            arrayOf("2026-11-30", "2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04", "2026-12-05", "2026-12-06"),
            ReadingDays.weekKeys(-1, sunday, zone),
        )

        val monday = at("2026-12-14")
        assertArrayEquals(
            arrayOf("2026-12-14", "2026-12-15", "2026-12-16", "2026-12-17", "2026-12-18", "2026-12-19", "2026-12-20"),
            ReadingDays.weekKeys(0, monday, zone),
        )
    }

    @Test
    fun weekKeysCrossMonthAndYear() {
        assertArrayEquals(
            arrayOf("2026-11-23", "2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27", "2026-11-28", "2026-11-29"),
            ReadingDays.weekKeys(-2, at("2026-12-09"), zone),
        )
        assertArrayEquals(
            arrayOf("2026-12-28", "2026-12-29", "2026-12-30", "2026-12-31", "2027-01-01", "2027-01-02", "2027-01-03"),
            ReadingDays.weekKeys(0, at("2027-01-01"), zone),
        )
    }

    @Test
    fun weekRangeLabelUsesShortWordsThenDateRange() {
        val now = at("2026-12-14")
        assertEquals("本周", ReadingDays.weekRangeLabel(0, now, zone))
        assertEquals("上周", ReadingDays.weekRangeLabel(-1, now, zone))
        assertEquals("11/30–12/06", ReadingDays.weekRangeLabel(-2, now, zone))
    }

    @Test
    fun weekRangeLabelCrossesYear() {
        assertEquals("12/28–01/03", ReadingDays.weekRangeLabel(-2, at("2027-01-11"), zone))
    }
}
