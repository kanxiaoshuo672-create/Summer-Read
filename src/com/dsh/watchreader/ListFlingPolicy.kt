package com.dsh.watchreader

import kotlin.math.abs

/**
 * 松手惯性启动的纯逻辑门槛。
 *
 * 距离、速度、边界和手势方向都由调用方换算好传入，便于主机 JVM 单测；
 * 这里不读 Android View，也不创建 VelocityTracker / OverScroller。
 */
internal class ListFlingPolicy(
    private val minVelocity: Float,
    private val maxVelocity: Float,
    private val minTravel: Float,
) {
    fun shouldStart(
        velocityY: Float,
        maxDy: Float,
        maxDx: Float,
        scrollChanged: Boolean,
        maxScroll: Int,
        blocked: Boolean,
    ): Boolean {
        if (blocked || !scrollChanged || maxScroll <= 0) return false
        if (!velocityY.isFinite() || maxDy <= minTravel || maxDy <= maxDx) return false
        return abs(velocityY) >= minVelocity
    }

    fun clampVelocity(velocityY: Float): Float =
        if (!velocityY.isFinite()) 0f else velocityY.coerceIn(-maxVelocity, maxVelocity)
}
