package com.dsh.watchreader.repository

import com.dsh.watchreader.reading.ReaderSessionCoordinator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阅读数据只能走两条生产入口：进度 saveProgress，时长 ReaderSessionCoordinator。
 * 旧的直接写统计/会话接口已移除，防止新代码绕过幂等结算。
 */
class ReadingDataEntryTest {
    @Test
    fun readingStateStoreNoLongerExposesDirectSessionOrStatisticsWrites() {
        val names = ReadingStateStore::class.java.methods.mapTo(hashSetOf()) { it.name }
        assertFalse("session marker must be owned by ReaderSessionCoordinator",
            names.contains("startReading") || names.contains("stopReading"))
        assertFalse("statistics writes must be owned by ReaderSessionCoordinator",
            names.contains("recordReading"))
        assertTrue(names.contains("saveProgress"))
        assertTrue(names.contains("bookSeconds"))
    }
}
