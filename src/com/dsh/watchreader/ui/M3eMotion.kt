package com.dsh.watchreader.ui

import android.animation.ValueAnimator
import android.view.animation.PathInterpolator

/**
 * M3E 自定义 Canvas 页面共用的动效常量与轻量工具。
 *
 * 插值器只在进程内创建一次；绘制过程中不要再 new PathInterpolator / ValueAnimator。
 * 所有动画进度都写入调用方的 Float 字段，由 invalidate()/postInvalidateOnAnimation()
 * 驱动，onDraw 内保持零分配。页面销毁时必须 cancel 自己持有的 ValueAnimator。
 */
internal object M3eMotion {
    /** Expressive 的强调曲线：快进慢出，按压与展开共用。 */
    @JvmField
    val EMPHASIZED_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)

    const val PRESS_DOWN_MS = 80L
    const val PRESS_UP_MS = 150L
    const val STATE_TRANSITION_MS = 180L
    const val EXPAND_MS = 220L
    const val PROGRESS_MS = 240L

    /** 系统关闭动画时直接落到终值，不启动任何后台刷新。 */
    @JvmStatic
    fun enabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    @JvmStatic
    fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t.coerceIn(0f, 1f)

    /** ARGB 线性插值；用于警示态描边和按钮状态色，避免 onDraw 内创建 ArgbEvaluator。 */
    @JvmStatic
    fun blendColor(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val a = ((from ushr 24 and 0xFF) + (((to ushr 24 and 0xFF) - (from ushr 24 and 0xFF)) * k)).toInt()
        val r = ((from shr 16 and 0xFF) + (((to shr 16 and 0xFF) - (from shr 16 and 0xFF)) * k)).toInt()
        val g = ((from shr 8 and 0xFF) + (((to shr 8 and 0xFF) - (from shr 8 and 0xFF)) * k)).toInt()
        val b = ((from and 0xFF) + (((to and 0xFF) - (from and 0xFF)) * k)).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
