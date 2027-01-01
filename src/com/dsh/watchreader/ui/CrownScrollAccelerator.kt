package com.dsh.watchreader.ui

import kotlin.math.min

/**
 * 表冠连续旋转时叠加到基础滚动步长上的加速器。
 *
 * 只处理时间与方向，不持有 View、MotionEvent 或设置：
 * - 同方向连续事件间隔不超过 [continuousGapMs] 才累积；
 * - 前 [warmupEvents] 格保持基础步长，之后每格增加 [factorStep] 倍，倍率不超过 [maxFactor]；
 * - 单格绝对位移不超过 [maxStepDp]，避免最高灵敏度下连续转动时一次跳过大半屏；
 * - 反向、时间倒退或超过间隔立即清空连续状态，下一格回到基础速度。
 */
internal class CrownScrollAccelerator(
    private val maxFactor: Float = 8f,
    private val maxStepDp: Float = 96f,
    private val warmupEvents: Int = 2,
    private val factorStep: Float = 0.5f,
    private val continuousGapMs: Long = 320L,
) {
    private var lastEventTime = Long.MIN_VALUE
    private var lastSign = 0
    private var run = 0

    fun stepDp(baseDp: Float, eventTime: Long): Float {
        if (!baseDp.isFinite() || baseDp == 0f) {
            reset()
            return baseDp
        }
        val sign = if (baseDp > 0f) 1 else -1
        val dt = if (lastEventTime == Long.MIN_VALUE) Long.MAX_VALUE else eventTime - lastEventTime
        val continuous = lastSign == sign && eventTime > lastEventTime && dt <= continuousGapMs
        if (!continuous) run = 0
        run = (run + 1).coerceAtMost(1_000)
        lastEventTime = eventTime
        lastSign = sign
        val factor = if (run <= warmupEvents) {
            1f
        } else {
            min(maxFactor, 1f + (run - warmupEvents) * factorStep)
        }
        return (baseDp * factor).coerceIn(-maxStepDp, maxStepDp)
    }

    fun reset() {
        lastEventTime = Long.MIN_VALUE
        lastSign = 0
        run = 0
    }
}
