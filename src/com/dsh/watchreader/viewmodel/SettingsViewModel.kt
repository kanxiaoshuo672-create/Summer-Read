package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import com.dsh.watchreader.data.preferences.SettingsDataStore
import com.dsh.watchreader.repository.SettingsRepository
import kotlin.math.abs

internal class SettingsViewModel(private val repository: SettingsRepository) : ViewModel() {
    val state = repository.state
    val current get() = state.value

    enum class Toggle { TAP, CLEAN, PURE_READING, RECENT_ON_TOP, HAPTICS, REVERSE_CROWN }
    enum class Step { FONT_SIZE, BRIGHTNESS, LINE_SPACING, DPI, HAPTIC_STRENGTH, CROWN, TOUCH, TXT_CHAPTER_LIMIT }

    fun checked(toggle: Toggle): Boolean = when (toggle) {
        Toggle.TAP -> current.tapToPage
        Toggle.CLEAN -> current.cleanText
        Toggle.PURE_READING -> current.pureReading
        Toggle.RECENT_ON_TOP -> current.recentOnTop
        Toggle.HAPTICS -> current.hapticsEnabled
        Toggle.REVERSE_CROWN -> current.crownDirectionReversed
    }

    fun toggle(toggle: Toggle): Boolean {
        val value = !checked(toggle)
        when (toggle) {
            Toggle.TAP -> repository.setTapToPage(value)
            Toggle.CLEAN -> repository.setCleanText(value)
            Toggle.PURE_READING -> repository.setPureReading(value)
            Toggle.RECENT_ON_TOP -> repository.setRecentOnTop(value)
            Toggle.HAPTICS -> repository.setHapticsEnabled(value)
            Toggle.REVERSE_CROWN -> repository.setCrownDirectionReversed(value)
        }
        return value
    }

    fun cycleTheme() = repository.setTheme((current.theme + 1) % 5)
    fun cycleFont() = repository.setFontFace((current.fontFace + 1) % 3)

    /** 点按「排序方式」整行循环；关闭排序开关时也允许预先选择偏好。 */
    fun cycleShelfSortMode() =
        repository.setShelfSortMode(ShelfSortMode.fromOrdinal(current.shelfSortMode).next().ordinal)
    fun setBrightness(value: Int) = repository.setBrightness(value)
    fun adjustAutoSpeed(direction: Int) = repository.adjustAutoSpeed(direction)
    fun adjustCrownSensitivity(direction: Int) = repository.adjustCrownSensitivity(direction)

    fun adjustMenuFont(direction: Int) {
        val index = fonts.indexOf(current.fontSize).let { if (it >= 0) it else 1 }
        repository.setFontSize(fonts[(index + direction).coerceIn(fonts.indices)])
    }

    fun step(setting: Step, direction: Int) {
        when (setting) {
            Step.FONT_SIZE -> repository.setFontSize(next(fonts, current.fontSize, direction))
            Step.BRIGHTNESS -> setBrightness(((if (current.brightness < 0) 60 else current.brightness) + direction * 10).coerceIn(20, 100))
            Step.LINE_SPACING -> repository.setLineSpacing(next(lines, current.lineSpacing, direction))
            Step.DPI -> repository.setDpi(current.dpi + direction * SettingsDataStore.DPI_STEP)
            Step.HAPTIC_STRENGTH -> repository.setHapticStrength(current.hapticStrength + direction * SettingsDataStore.HAPTIC_STEP)
            Step.CROWN -> adjustCrownSensitivity(direction)
            Step.TOUCH -> repository.adjustTouchSensitivity(direction)
            Step.TXT_CHAPTER_LIMIT -> repository.setTxtChapterLimit(
                current.txtChapterLimit + direction * SettingsDataStore.TXT_CHAPTER_STEP,
            )
        }
    }

    private fun next(values: IntArray, current: Int, direction: Int): Int {
        val closest = values.indices.minBy { abs(values[it] - current) }
        return values[(closest + direction).coerceIn(values.indices)]
    }

    private companion object {
        val fonts = intArrayOf(12, 14, 16, 18, 20)
        val lines = intArrayOf(130, 150, 170, 190, 210)
    }
}
