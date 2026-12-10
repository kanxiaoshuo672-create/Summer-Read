package com.dsh.watchreader.reading

import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore

/**
 * 应用启动时的会话日志恢复。
 *
 * 正常路径由 ReaderSessionCoordinator 在打开书籍时重放；应用在阅读页崩溃后
 * 可能没有“恢复阅读”入口，因此 Repository 创建时也会尝试一次。
 */
internal object ReadingSessionRecovery {
    fun recover(statistics: ReadingStatisticsStore, sessions: ReadingSessionStore): Boolean {
        for (chunk in sessions.pendingChunks()) {
            if (statistics.isSettled(chunk.id)) {
                sessions.removePending(chunk.id)
                continue
            }
            if (!statistics.recordReading(
                    chunk.book, chunk.seconds, chunk.startWallMs, chunk.id, percent = chunk.percent,
                )
            ) {
                return false
            }
            sessions.removePending(chunk.id)
        }
        return true
    }
}
