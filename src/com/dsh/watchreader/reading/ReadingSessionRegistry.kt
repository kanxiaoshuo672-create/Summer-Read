package com.dsh.watchreader.reading

import com.dsh.watchreader.diagnostics.AppLog
import java.util.concurrent.atomic.AtomicReference

/** 供备份/传书恢复前强制提交当前会话。 */
internal interface ReadingSessionCheckpoint {
    /** @return false 表示时长落盘失败，调用方不得把本次备份/恢复当成一致状态。 */
    fun checkpointReadingSession(): Boolean
}

/**
 * 全局唯一活跃阅读会话注册表。
 *
 * ReadingViewModel 在 startSession 时注册、endSession/onCleared 时注销；备份
 * Manager 在读写前调用 checkpointAll()，确保当前尚未落盘的会话时长先写入。
 */
internal object ReadingSessionRegistry {
    private val active = AtomicReference<ReadingSessionCheckpoint?>(null)
    private val openReaders = java.util.concurrent.atomic.AtomicInteger(0)

    fun registerOpen() {
        openReaders.incrementAndGet()
    }

    fun unregisterOpen() {
        openReaders.updateAndGet { current -> if (current > 0) current - 1 else 0 }
    }

    /** 阅读器（含菜单/目录/设置页）是否还持有打开的书籍。 */
    fun hasOpenReader(): Boolean = openReaders.get() > 0

    /**
     * 只允许一个计时中的会话。返回 false 表示另一个会话仍在运行：调用方必须停止
     * 新会话，避免备份/恢复只 checkpoint 到其中一个、另一个时长静默丢失。
     */
    fun register(session: ReadingSessionCheckpoint): Boolean {
        if (active.compareAndSet(null, session)) return true
        return active.get() === session
    }

    fun unregister(session: ReadingSessionCheckpoint) {
        active.compareAndSet(session, null)
    }

    fun hasActive(): Boolean = active.get() != null

    fun checkpointAll(): Boolean {
        val session = active.get() ?: return true
        return try {
            session.checkpointReadingSession()
        } catch (error: Exception) {
            // 备份/恢复必须知道这次 checkpoint 未确认；记录模块和异常类型便于定位，
            // 不记录书籍正文或路径。
            AppLog.w("ReadingSession", "checkpoint failed ${AppLog.errorClass(error)}")
            false
        }
    }

    /** 仅供测试隔离。 */
    internal fun resetForTest() {
        active.set(null)
        openReaders.set(0)
    }
}
