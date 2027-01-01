package com.dsh.watchreader.ui.reader

import kotlin.math.abs
import kotlin.math.floor

/** 快滑覆盖层的显式状态；长按候选计时由 TocView 管理。 */
internal enum class ChapterScrubPhase {
    LIST,
    SCRUBBING,
    ARMED_CENTER,
    IDLE,
    COMMITTING,
    CLOSING,
}

/**
 * 可调的映射参数。集中放在一处，方便按真机实测校准；首版不把它们当成
 * 所有设备通用的最终常量。
 */
internal data class ChapterScrubConfig(
    /** 进入中心确认圈的半径比例与退出回差。 */
    val armEnterRadius: Float = 0.42f,
    val armExitRadius: Float = 0.48f,
    /** IDLE 中心双击窗口与单次点击允许位移（dp）。 */
    val doubleTapMs: Long = 450L,
    val tapSlopDp: Float = 12f,
    /** 慢/中/快三档的局部角度步进：每移动多少度跨一个目录项。 */
    val slowDegPerItem: Float = 1.0f,
    val mediumDegPerItem: Float = 0.4f,
    val fastDegPerItem: Float = 0.15f,
    /** 角度速度阈值，单位 deg/ms。 */
    val mediumSpeed: Float = 0.006f,
    val fastSpeed: Float = 0.02f,
    /** 累积不足该比例时不跨项，降低边界抖动。 */
    val deadzoneItems: Float = 0.55f,
    /** 明显大范围移动时回到全局角度映射；表冠微调后的本次手势不启用，避免回退微调。 */
    val coarseJumpDeg: Float = 16f,
    val coarseJumpItems: Int = 16,
    /** 表冠连续事件的时间窗与单次最大步进。 */
    val crownFastMs: Long = 48L,
    val crownMediumMs: Long = 110L,
    val crownResetMs: Long = 500L,
    val crownMaxStep: Int = 10,
)

/**
 * 纯 Kotlin 快滑状态机与章节映射。
 *
 * - 角度粗定位：整个弧段稳定覆盖 0..lastIndex；
 * - 速度分级精调：按最近移动速度改变每个目录项占用的角度；
 * - 表冠微调后本次手势禁用绝对粗定位，避免微调结果被回退；
 * - 死区/迟滞：累积未超过阈值不切换，停手后预览稳定；
 * - 不持有 View/Canvas/Handler/Book，也不做正文 IO。
 */
internal class ChapterScrubState(
    val itemCount: Int,
    val initialIndex: Int,
    val config: ChapterScrubConfig = ChapterScrubConfig(),
) {
    var phase: ChapterScrubPhase = ChapterScrubPhase.LIST
        private set
    var previewIndex: Int = initialIndex.coerceIn(0, (itemCount - 1).coerceAtLeast(0))
        private set
    /** 当前唤出侧：-1 左、+1 右、0 无。 */
    var side: Int = ChapterScrubGeometry.SIDE_NONE
        private set
    var thetaTarget: Float = ChapterScrubGeometry.angleForIndex(previewIndex, itemCount)
        private set
    /** 平滑后的角度速度，供绘制调整波峰宽度/高度。 */
    var angularSpeed: Float = 0f
        private set

    private var coarseAngle = thetaTarget
    private var lastAngle = thetaTarget
    private var lastMoveTime = -1L
    private var accumulator = 0f
    private var accumulatorDirection = 0
    private var lastCrownTime = -1L
    private var crownRun = 0
    private var lastCrownDirection = 0
    private var crownFineTuned = false
    private var firstTapTime = -1L
    private var firstTapX = 0f
    private var firstTapY = 0f

    val active: Boolean
        get() = phase != ChapterScrubPhase.LIST

    val canConfirm: Boolean
        get() = phase == ChapterScrubPhase.SCRUBBING || phase == ChapterScrubPhase.ARMED_CENTER

    fun beginScrub(angleDeg: Float, side: Int, nowMs: Long): Boolean {
        if (itemCount <= 1 || side == ChapterScrubGeometry.SIDE_NONE) return false
        if (phase != ChapterScrubPhase.LIST && phase != ChapterScrubPhase.IDLE) return false
        this.side = side
        previewIndex = ChapterScrubGeometry.indexForAngle(angleDeg, itemCount)
        thetaTarget = ChapterScrubGeometry.angleForIndex(previewIndex, itemCount)
        coarseAngle = angleDeg
        lastAngle = angleDeg
        lastMoveTime = nowMs
        accumulator = 0f
        accumulatorDirection = 0
        lastCrownTime = -1L
        crownRun = 0
        lastCrownDirection = 0
        crownFineTuned = false
        firstTapTime = -1L
        angularSpeed = 0f
        phase = ChapterScrubPhase.SCRUBBING
        return true
    }

    data class MoveOutcome(
        val previewChanged: Boolean,
        val enteredCenter: Boolean,
        val leftCenter: Boolean,
    )

    /**
     * 手指位置更新。[radiusRatio] 是以圆屏半径归一化后的中心距离。
     * 中心区有回差；中心内锁定预览项，松手即提交，中心外松手进入预览态。
     */
    fun move(angleDeg: Float, radiusRatio: Float, nowMs: Long): MoveOutcome {
        val before = previewIndex
        var entered = false
        var left = false
        if (phase == ChapterScrubPhase.SCRUBBING && radiusRatio.isFinite() &&
            radiusRatio < config.armEnterRadius
        ) {
            phase = ChapterScrubPhase.ARMED_CENTER
            entered = true
        } else if (phase == ChapterScrubPhase.ARMED_CENTER && radiusRatio.isFinite() &&
            radiusRatio >= config.armExitRadius
        ) {
            phase = ChapterScrubPhase.SCRUBBING
            left = true
        }
        if (phase == ChapterScrubPhase.ARMED_CENTER || phase != ChapterScrubPhase.SCRUBBING) {
            // 中心圈里预览锁定，但手指角度仍要跟随；否则退出中心时会把圈内
            // 积累的角度差一次性算成跨章跳变。
            if (angleDeg.isFinite()) lastAngle = angleDeg
            lastMoveTime = nowMs
            angularSpeed = 0f
            accumulator = 0f
            accumulatorDirection = 0
            return MoveOutcome(false, entered, left)
        }
        if (!angleDeg.isFinite()) {
            lastMoveTime = nowMs
            return MoveOutcome(false, entered, left)
        }

        val dt = if (lastMoveTime >= 0L) (nowMs - lastMoveTime).coerceAtLeast(1L) else 1L
        val deltaAngle = angleDeg - lastAngle
        val rawSpeed = abs(deltaAngle) / dt
        angularSpeed = if (angularSpeed <= 0f) rawSpeed else angularSpeed * 0.7f + rawSpeed * 0.3f

        if (abs(deltaAngle) > 0.0001f) {
            val global = ChapterScrubGeometry.indexForAngle(angleDeg, itemCount)
            val coarseMove = !crownFineTuned && abs(angleDeg - coarseAngle) >= config.coarseJumpDeg
            val endpoint = !crownFineTuned && (global == 0 || global == itemCount - 1)
            if ((coarseMove && abs(global - previewIndex) >= config.coarseJumpItems) ||
                (endpoint && global != previewIndex)
            ) {
                previewIndex = global
                coarseAngle = angleDeg
                accumulator = 0f
                accumulatorDirection = 0
            } else {
                val degPerItem = when {
                    angularSpeed >= config.fastSpeed -> config.fastDegPerItem
                    angularSpeed >= config.mediumSpeed -> config.mediumDegPerItem
                    else -> config.slowDegPerItem
                }
                accumulator += deltaAngle / degPerItem
                val direction = when {
                    accumulator > 0f -> 1
                    accumulator < 0f -> -1
                    else -> 0
                }
                if (direction != 0 && accumulatorDirection != 0 && direction != accumulatorDirection) {
                    // 反向先重新累计，短暂抖动不会立即连续倒跨章节。
                    accumulator = 0f
                }
                if (direction != 0) accumulatorDirection = direction
                if (abs(accumulator) >= config.deadzoneItems) {
                    val steps = if (abs(accumulator) < 1f) {
                        if (accumulator > 0f) 1 else -1
                    } else {
                        accumulator.toInt()
                    }
                    if (steps != 0) {
                        previewIndex = (previewIndex + steps)
                            .coerceIn(0, (itemCount - 1).coerceAtLeast(0))
                        accumulator -= steps
                    }
                }
            }
            thetaTarget = ChapterScrubGeometry.angleForIndex(previewIndex, itemCount)
        }
        lastAngle = angleDeg
        lastMoveTime = nowMs
        return MoveOutcome(previewIndex != before, entered, left)
    }

    /** 松手：中心确认圈内立即提交；其他区域保留预览并进入 IDLE。 */
    fun release(): Boolean = when (phase) {
        ChapterScrubPhase.ARMED_CENTER -> {
            phase = ChapterScrubPhase.COMMITTING
            true
        }
        ChapterScrubPhase.SCRUBBING -> {
            phase = ChapterScrubPhase.IDLE
            false
        }
        else -> false
    }

    /**
     * IDLE 中心双击。中心外松手停在预览态后，可用这条路径进入 COMMITTING。
     * 坐标是相对该次按下/抬起的屏幕位置；两次点击位移都必须不超过 [slop]。
     * 返回 true 表示已进入 COMMITTING。
     */
    fun centerTap(nowMs: Long, x: Float, y: Float, slop: Float, downMs: Long = nowMs): Boolean {
        if (phase != ChapterScrubPhase.IDLE) return false
        if (firstTapTime >= 0L) {
            // 用第二次按下时刻与第一次按下时刻比较；第二次抬手慢一点不会白白超时。
            val elapsed = downMs - firstTapTime
            if (elapsed in 0..config.doubleTapMs &&
                abs(x - firstTapX) <= slop && abs(y - firstTapY) <= slop
            ) {
                firstTapTime = -1L
                phase = ChapterScrubPhase.COMMITTING
                return true
            }
        }
        firstTapTime = downMs
        firstTapX = x
        firstTapY = y
        return false
    }

    /** 中心区外开始的新手势应让上一颗未完成的第一击失效。 */
    fun clearCenterTap() {
        firstTapTime = -1L
    }

    /**
     * 表冠选择：慢转 1 项，连续快转加速，但不超过 [config.crownMaxStep]。
     * 与列表滚动方向保持一致：正 delta 向上/向前减少下标。
     */
    fun onCrown(delta: Float, eventTime: Long): Int {
        if (phase != ChapterScrubPhase.SCRUBBING && phase != ChapterScrubPhase.IDLE) return -1
        if (delta == 0f || !delta.isFinite()) return -1
        val direction = if (delta > 0f) -1 else 1
        var factor = 1
        if (lastCrownTime >= 0L) {
            val dt = eventTime - lastCrownTime
            if (lastCrownDirection != 0 && direction != lastCrownDirection) {
                // 反向旋转立即回到基础步进，避免高速状态突然反向冲过头。
                crownRun = 0
                factor = 1
            } else if (dt <= 0L) {
                // eventTime 不递增：不使用加速，避免异常间隔被当成连续高速转动。
                crownRun = 0
                factor = 1
            } else if (dt <= config.crownFastMs) {
                crownRun = (crownRun + 1).coerceAtMost(4)
                factor = when (crownRun) {
                    1 -> 2
                    2 -> 3
                    3 -> 5
                    else -> 6
                }
            } else if (dt <= config.crownMediumMs) {
                crownRun = 0
                factor = 2
            } else {
                crownRun = 0
                factor = 1
            }
        }
        lastCrownDirection = direction
        if (eventTime > lastCrownTime) lastCrownTime = eventTime
        val magnitude = abs(delta)
        val units = floor(magnitude).toInt().coerceAtLeast(1)
        // 先扩宽到 Long 再乘，避免异常大的 AXIS_SCROLL 造成 Int 溢出后反向跳。
        val step = (units.toLong() * factor)
            .coerceAtMost(config.crownMaxStep.toLong())
            .toInt()
        val next = (previewIndex + direction * step)
            .coerceIn(0, (itemCount - 1).coerceAtLeast(0))
        if (next == previewIndex) return -1
        previewIndex = next
        thetaTarget = ChapterScrubGeometry.angleForIndex(previewIndex, itemCount)
        crownFineTuned = true
        accumulator = 0f
        firstTapTime = -1L
        return previewIndex
    }

    /** 取消覆盖层，进入收尾动画；绝不提交。 */
    fun cancel(): Boolean {
        if (phase == ChapterScrubPhase.LIST || phase == ChapterScrubPhase.CLOSING) return false
        phase = ChapterScrubPhase.CLOSING
        firstTapTime = -1L
        return true
    }

    /** 收尾动画结束，回到普通目录。 */
    fun finishClose() {
        if (phase != ChapterScrubPhase.CLOSING) return
        phase = ChapterScrubPhase.LIST
        side = ChapterScrubGeometry.SIDE_NONE
        accumulator = 0f
        accumulatorDirection = 0
        angularSpeed = 0f
        firstTapTime = -1L
        lastCrownTime = -1L
    }

    /** 生命周期强制清理：不播放动画，也不提交。 */
    fun reset() {
        phase = ChapterScrubPhase.LIST
        side = ChapterScrubGeometry.SIDE_NONE
        previewIndex = initialIndex.coerceIn(0, (itemCount - 1).coerceAtLeast(0))
        thetaTarget = ChapterScrubGeometry.angleForIndex(previewIndex, itemCount)
        coarseAngle = thetaTarget
        lastAngle = thetaTarget
        lastMoveTime = -1L
        accumulator = 0f
        accumulatorDirection = 0
        angularSpeed = 0f
        firstTapTime = -1L
        lastCrownTime = -1L
        crownRun = 0
        lastCrownDirection = 0
        crownFineTuned = false
    }
}
