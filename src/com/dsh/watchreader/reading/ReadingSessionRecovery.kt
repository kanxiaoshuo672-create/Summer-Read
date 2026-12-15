package com.dsh.watchreader.reading

import com.dsh.watchreader.data.preferences.ReadingSessionStore
import com.dsh.watchreader.data.preferences.ReadingStatisticsStore

/**
 * 会话日志恢复。
 *
 * 正常路径由 ReaderSessionCoordinator 在打开书籍时重放；应用在阅读页崩溃后
 * 可能没有“恢复阅读”入口，因此 Repository 创建时也会尝试一次。PENDING /
 * PROCESSING / COMMITTED 都要处理，是否幂等由统计写入里的 chunkId 标记决定。
 */
internal object ReadingSessionRecovery {
    fun recover(statistics: ReadingStatisticsStore, sessions: ReadingSessionStore): Boolean {
        for (chunk in sessions.pendingChunks()) {
            // COMMITTED 且幂等标记存在表示只差清理；标记不存在时仍按未结算重试。
            if (!statistics.isSettled(chunk.id)) {
                if (!statistics.recordReading(
                        chunk.book,
                        chunk.seconds,
                        chunk.startWallMs,
                        chunk.id,
                        percent = chunk.percent,
                        bookId = chunk.bookId.takeIf { it.isNotBlank() },
                        progressDelta = chunk.progressDelta,
                    )
                ) {
                    return false
                }
            }
            // 统计已确认。清理失败不丢数据：日志仍保留，下次启动继续清理。
            if (!sessions.completePending(chunk.id)) {
                sessions.markCommitted(chunk.id)
            }
        }
        return true
    }
}
