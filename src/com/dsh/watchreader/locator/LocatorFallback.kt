package com.dsh.watchreader.locator

/**
 * 恢复顺序的纯策略部分：定位成功 → 原有 canonical 坐标 → 百分比 → 无可用位置。
 *
 * 章节标题识别由调用方在进入百分比之前完成；本类不接触存储和界面，也不会
 * 修改任何输入。所有失败都保留原因，方便上层只记录类别而不保存敏感原文。
 */
internal sealed interface LocatorFallbackDecision {
    data class Located(val chapter: Int, val offset: Int) : LocatorFallbackDecision

    data class Canonical(
        val chapter: Int,
        val offset: Int,
        val cause: LocatorFailure,
    ) : LocatorFallbackDecision

    data class Percent(val percent: Int, val cause: LocatorFailure) : LocatorFallbackDecision

    data object Unavailable : LocatorFallbackDecision
}

internal object LocatorFallback {
    fun choose(
        resolution: LocatorResolution?,
        chapter: Int?,
        offset: Int?,
        percent: Int? = null,
    ): LocatorFallbackDecision {
        val cause: LocatorFailure
        if (resolution is LocatorResolution.Located) {
            if (resolution.chapter >= 0 && resolution.offset >= 0) {
                return LocatorFallbackDecision.Located(resolution.chapter, resolution.offset)
            }
            cause = LocatorFailure.INVALID_VALUE
        } else {
            cause = if (resolution is LocatorResolution.Failed) {
                resolution.reason
            } else {
                LocatorFailure.MISSING
            }
        }

        if (chapter != null && offset != null && chapter >= 0 && offset >= 0) {
            return LocatorFallbackDecision.Canonical(chapter, offset, cause)
        }
        if (percent != null && percent in 0..100) {
            return LocatorFallbackDecision.Percent(percent, cause)
        }
        return LocatorFallbackDecision.Unavailable
    }
}
