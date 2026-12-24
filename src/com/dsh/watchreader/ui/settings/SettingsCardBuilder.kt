package com.dsh.watchreader.ui.settings

/** 设置页卡片的纯布局描述；不持有 RectF/Paint/View。 */
internal data class SettingsCardSpec(
    val type: Int,
    val bounds: SettingsCardLayout.Bounds,
    val minus: SettingsCardLayout.Bounds? = null,
    val plus: SettingsCardLayout.Bounds? = null,
    val test: SettingsCardLayout.Bounds? = null,
    val segments: List<SettingsCardLayout.Bounds> = emptyList(),
    val first: Boolean = false,
    val last: Boolean = false,
    val stackedSwitch: Boolean = false,
) {
    companion object {
        const val T_THEME = 0
        const val T_TAP = 1
        const val T_CLEAN = 2
        const val T_PURE_READING = 20
        const val T_FONT = 3
        const val T_SIZE = 4
        const val T_BRIGHT = 5
        const val T_LINE = 6
        const val T_UI = 7
        const val T_MODES = 8
        const val T_BACK = 9
        const val T_BACKUP = 11
        const val T_ABOUT = 12
        const val T_PREVIEW = 13
        const val T_HAPTIC = 14
        const val T_HAPTIC_STRENGTH = 15
        const val T_GUIDE = 16
        const val T_CROWN = 17
        const val T_TOUCH = 18
        const val T_CROWN_REVERSE = 19
        const val T_TXT_CHAPTER_LIMIT = 21
        const val T_RECENT_ON_TOP = 22
        const val T_SHELF_SORT_MODE = 23

        fun isStep(type: Int): Boolean = when (type) {
            T_SIZE, T_BRIGHT, T_LINE, T_UI, T_HAPTIC_STRENGTH, T_CROWN, T_TOUCH,
            T_TXT_CHAPTER_LIMIT -> true
            else -> false
        }

        fun isToggle(type: Int): Boolean = when (type) {
            T_TAP, T_CLEAN, T_PURE_READING, T_RECENT_ON_TOP, T_HAPTIC, T_CROWN_REVERSE -> true
            else -> false
        }
    }
}

/** 一整页设置卡片的几何结果。 */
internal data class SettingsCardPage(
    val cards: List<SettingsCardSpec>,
    val pad: Float,
    val prefLabelY: Float,
    val showLabelY: Float,
    val dataLabelY: Float,
    val contentH: Float,
)

/**
 * 按现有顺序和尺寸构建设置卡片。
 *
 * 输入是像素/密度等标量；预览卡高度由调用方用 StaticLayout 量好后传入，因此
 * 这里可以在 host JVM 验证顺序、分组、步进器/分段/窄屏开关几何。
 */
internal object SettingsCardBuilder {
    private const val MODE_COUNT = 4

    /**
     * 与 Ui.CARD_GROUP_GAP / Ui.cardHorizontalPad 保持同一数值。
     * 这里保留纯浮点实现，避免 host JVM 测试加载含 Android Typeface 的 Ui 类。
     */
    private const val GROUP_GAP = 2.5f

    private fun horizontalPad(width: Int, unit: Float): Float = maxOf(width * .10f, 12 * unit)

    fun cardWidth(width: Int, unit: Float): Float =
        width - 2 * horizontalPad(width, unit)

    fun build(
        width: Int,
        height: Int,
        unit: Float,
        switchWidth: Float,
        previewHeight: Float,
    ): SettingsCardPage {
        if (width <= 0) return SettingsCardPage(emptyList(), 0f, 0f, 0f, 0f, 0f)
        val pad = horizontalPad(width, unit)
        val cardW = width - 2 * pad
        val headerH = 50 * unit
        val rowH = 72 * unit
        val stepH = 116 * unit
        val hapticH = 148 * unit
        val toggleH = if (SettingsCardLayout.needsStackedSwitch(cardW, unit, switchWidth)) {
            110 * unit
        } else {
            rowH
        }
        val columns = SettingsCardLayout.segmentColumns(cardW, unit)
        val modesH = (116 + 48 * (MODE_COUNT / columns - 1)) * unit
        val previewH = 64 * unit + previewHeight + 16 * unit
        // 关于卡片比普通行多一行仓库地址，给地址留出第三行。
        val aboutH = 96 * unit
        val cards = mutableListOf<SettingsCardSpec>()
        var y = 20 * unit + headerH

        fun row(
            type: Int,
            rowHeight: Float,
            first: Boolean = false,
            last: Boolean = false,
            gapBelow: Float = if (last) 0f else GROUP_GAP * unit,
        ) {
            cards += card(type, pad, cardW, y, rowHeight, unit, columns, switchWidth, first, last)
            y += rowHeight + gapBelow
        }

        val prefLabelY = y + 11 * unit
        y += 22 * unit
        row(SettingsCardSpec.T_THEME, rowH, first = true)
        row(SettingsCardSpec.T_TAP, toggleH)
        row(SettingsCardSpec.T_CLEAN, toggleH)
        row(SettingsCardSpec.T_PURE_READING, toggleH)
        row(SettingsCardSpec.T_RECENT_ON_TOP, toggleH)
        row(SettingsCardSpec.T_SHELF_SORT_MODE, rowH)
        row(SettingsCardSpec.T_TXT_CHAPTER_LIMIT, stepH)
        row(SettingsCardSpec.T_HAPTIC, toggleH)
        row(SettingsCardSpec.T_HAPTIC_STRENGTH, hapticH)
        row(SettingsCardSpec.T_CROWN, stepH)
        row(SettingsCardSpec.T_CROWN_REVERSE, toggleH)
        row(SettingsCardSpec.T_TOUCH, stepH)
        row(SettingsCardSpec.T_FONT, rowH, last = true, gapBelow = 18 * unit)

        val showLabelY = y + 11 * unit
        y += 22 * unit
        row(SettingsCardSpec.T_SIZE, stepH, first = true)
        row(SettingsCardSpec.T_BRIGHT, stepH)
        row(SettingsCardSpec.T_LINE, stepH)
        row(SettingsCardSpec.T_PREVIEW, previewH)
        row(SettingsCardSpec.T_UI, stepH)
        row(SettingsCardSpec.T_MODES, modesH, last = true, gapBelow = 18 * unit)

        val dataLabelY = y + 11 * unit
        y += 22 * unit
        row(SettingsCardSpec.T_BACKUP, rowH, first = true)
        row(SettingsCardSpec.T_GUIDE, rowH)
        row(SettingsCardSpec.T_ABOUT, aboutH, last = true, gapBelow = 12 * unit)
        row(SettingsCardSpec.T_BACK, 48 * unit, first = true, last = true)
        // The final row can rest across the widest part of the round display.
        val contentH = y + maxOf(0f, (height - 48 * unit) / 2f)
        return SettingsCardPage(cards, pad, prefLabelY, showLabelY, dataLabelY, contentH)
    }

    private fun card(
        type: Int,
        pad: Float,
        cardW: Float,
        top: Float,
        cardH: Float,
        unit: Float,
        columns: Int,
        switchWidth: Float,
        first: Boolean,
        last: Boolean,
    ): SettingsCardSpec {
        val left = pad
        val right = pad + cardW
        val innerLeft = left + 14 * unit
        val innerRight = right - 14 * unit
        val step = if (SettingsCardSpec.isStep(type)) {
            SettingsCardLayout.stepBounds(
                innerLeft, innerRight, top, unit,
                withTest = type == SettingsCardSpec.T_HAPTIC_STRENGTH,
            )
        } else {
            null
        }
        val segments = if (type == SettingsCardSpec.T_MODES) {
            SettingsCardLayout.modeSegments(
                innerLeft, innerRight, top, unit, MODE_COUNT, columns,
            )
        } else {
            emptyList()
        }
        return SettingsCardSpec(
            type = type,
            bounds = SettingsCardLayout.Bounds(left, top, right, top + cardH),
            minus = step?.minus,
            plus = step?.plus,
            test = step?.test,
            segments = segments,
            first = first,
            last = last,
            stackedSwitch = SettingsCardSpec.isToggle(type) &&
                SettingsCardLayout.needsStackedSwitch(cardW, unit, switchWidth),
        )
    }
}
