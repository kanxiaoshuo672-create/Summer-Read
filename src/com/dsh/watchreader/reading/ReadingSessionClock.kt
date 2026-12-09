package com.dsh.watchreader.reading

import android.os.SystemClock

/** 一次可落盘的会话增量。 */
internal data class ReadingSessionChunk(
    val seconds: Int,
    val startWallMs: Long,
)

/**
 * 阅读会话计时器。
 *
 * - 用 uptime 计算经过时间，避免用户调系统时间影响本次会话；
 * - 每次 checkpoint 只提交整秒，并保留不足一秒的余量到下一位；
 * - 提交后把锚点推进到“本次提交的末尾”，不会重复累计；
 * - 提供注入时钟的构造函数，便于单元测试跨午夜/重复提交。
 */
internal class ReadingSessionClock(
    private val uptime: () -> Long = { SystemClock.uptimeMillis() },
    private val wall: () -> Long = { System.currentTimeMillis() },
) {
    private var anchorUptime = 0L
    private var anchorWall = 0L
    private var running = false

    @Synchronized
    fun start(): Boolean {
        if (running) return false
        anchorUptime = uptime()
        anchorWall = wall()
        running = true
        return true
    }

    @Synchronized
    fun isRunning(): Boolean = running

    @Synchronized
    fun currentSeconds(): Int {
        if (!running) return 0
        val elapsed = uptime() - anchorUptime
        if (elapsed <= 0) return 0
        return (elapsed / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * 提交截至当前时刻的整秒，并重置起点；返回 null 表示没有整秒可提交。
     * 不足一秒的余量保留在锚点中，下一次 checkpoint 会继续累计。
     */
    @Synchronized
    fun checkpoint(): ReadingSessionChunk? {
        if (!running) return null
        return drain(keepRunning = true)
    }

    /** 结束会话，返回最后一段增量并停止计时。 */
    @Synchronized
    fun stop(): ReadingSessionChunk? {
        if (!running) return null
        val chunk = drain(keepRunning = false)
        running = false
        anchorUptime = 0L
        anchorWall = 0L
        return chunk
    }

    private fun drain(keepRunning: Boolean): ReadingSessionChunk? {
        val nowUp = uptime()
        val nowWall = wall()
        val elapsed = nowUp - anchorUptime
        if (elapsed <= 0) {
            // uptime 异常（理论上只在重启后发生）；重新锚定，避免负数或卡死。
            anchorUptime = nowUp
            anchorWall = nowWall
            return null
        }
        val seconds = (elapsed / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (seconds <= 0) return null
        val remainder = elapsed % 1000L
        val chunk = ReadingSessionChunk(seconds, anchorWall)
        // 保留余量：新锚点是当前整秒的起点；墙钟也同步到同一位置，跨午夜拆分连续。
        anchorUptime = nowUp - remainder
        anchorWall = nowWall - remainder
        if (!keepRunning) running = false
        return chunk
    }
}
