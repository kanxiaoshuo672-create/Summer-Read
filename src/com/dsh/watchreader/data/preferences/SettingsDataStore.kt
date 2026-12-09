package com.dsh.watchreader.data.preferences

import android.content.SharedPreferences

/**
 * 阅读设置与新手引导的唯一入口。
 *
 * 应用内 DPI、旧版 uiScale 迁移和自动滚动档位迁移都在这里完成，业务层不再
 * 直接读取 SharedPreferences。
 */
internal class SettingsDataStore(private val access: PreferenceAccess) {
    data class Values(
        val onboardingDone: Boolean,
        val fontSize: Int,
        val lineSpacing: Int,
        val theme: Int,
        val dpi: Int,
        val fontFace: Int,
        val cleanText: Boolean,
        val brightness: Int,
        val tapToPage: Boolean,
        val hapticsEnabled: Boolean,
        val hapticStrength: Int,
        val autoSpeed: Int,
        val crownSensitivity: Int,
        val crownDirectionReversed: Boolean,
        val touchSensitivity: Int,
    )

    fun read(): Values = access.read { prefs ->
        Values(
            onboardingDone = prefs.getBoolean(ReadingPreferenceKeys.ONBOARDING_DONE, false),
            fontSize = prefs.getInt(ReadingPreferenceKeys.FONT_SIZE, 14),
            lineSpacing = prefs.getInt(ReadingPreferenceKeys.LINE_SPACING, 170),
            theme = prefs.getInt(ReadingPreferenceKeys.THEME, 4),
            dpi = dpi(prefs),
            fontFace = prefs.getInt(ReadingPreferenceKeys.FONT_FACE, 1),
            cleanText = prefs.getBoolean(ReadingPreferenceKeys.CLEAN_TEXT, true),
            brightness = prefs.getInt(ReadingPreferenceKeys.BRIGHTNESS, -1),
            tapToPage = prefs.getBoolean(ReadingPreferenceKeys.TAP_TO_PAGE, true),
            hapticsEnabled = prefs.getBoolean(ReadingPreferenceKeys.HAPTICS, true),
            hapticStrength = prefs.getInt(ReadingPreferenceKeys.HAPTIC_STRENGTH, HAPTIC_DEFAULT)
                .coerceIn(HAPTIC_MIN, HAPTIC_MAX),
            autoSpeed = autoSpeed(prefs),
            crownSensitivity = prefs.getInt(ReadingPreferenceKeys.CROWN_SENSITIVITY, CROWN_DEFAULT)
                .coerceIn(CROWN_MIN, CROWN_MAX),
            crownDirectionReversed = prefs.getBoolean(ReadingPreferenceKeys.CROWN_REVERSED, false),
            touchSensitivity = prefs.getInt(ReadingPreferenceKeys.TOUCH_SENSITIVITY, 100)
                .coerceIn(TOUCH_MIN, TOUCH_MAX),
        )
    }

    fun setOnboardingDone(done: Boolean = true) = putBoolean(ReadingPreferenceKeys.ONBOARDING_DONE, done)
    fun setFontSize(value: Int) = putInt(ReadingPreferenceKeys.FONT_SIZE, value)
    fun setLineSpacing(value: Int) = putInt(ReadingPreferenceKeys.LINE_SPACING, value)
    fun setTheme(value: Int) = putInt(ReadingPreferenceKeys.THEME, value)
    fun setDpi(value: Int) = putInt(ReadingPreferenceKeys.DPI, value.coerceIn(DPI_MIN, DPI_MAX))
    fun setFontFace(value: Int) = putInt(ReadingPreferenceKeys.FONT_FACE, value)
    fun setCleanText(value: Boolean) = putBoolean(ReadingPreferenceKeys.CLEAN_TEXT, value)
    fun setBrightness(value: Int) = putInt(ReadingPreferenceKeys.BRIGHTNESS, value)
    fun setTapToPage(value: Boolean) = putBoolean(ReadingPreferenceKeys.TAP_TO_PAGE, value)
    fun setHapticsEnabled(value: Boolean) = putBoolean(ReadingPreferenceKeys.HAPTICS, value)
    fun setHapticStrength(value: Int) =
        putInt(ReadingPreferenceKeys.HAPTIC_STRENGTH, value.coerceIn(HAPTIC_MIN, HAPTIC_MAX))

    fun setAutoSpeed(value: Int) =
        putInt(ReadingPreferenceKeys.AUTO_SPEED, value.coerceIn(AUTO_SPEED_MIN, AUTO_SPEED_MAX))

    fun adjustAutoSpeed(steps: Int): Boolean {
        val current = read().autoSpeed
        val next = (current + steps.toLong() * AUTO_SPEED_STEP)
            .coerceIn(AUTO_SPEED_MIN.toLong(), AUTO_SPEED_MAX.toLong()).toInt()
        if (next == current) return false
        setAutoSpeed(next)
        return true
    }

    fun adjustCrownSensitivity(direction: Int): Int {
        val next = (read().crownSensitivity + direction.coerceIn(-1, 1) * CROWN_STEP)
            .coerceIn(CROWN_MIN, CROWN_MAX)
        putInt(ReadingPreferenceKeys.CROWN_SENSITIVITY, next)
        return next
    }

    fun setCrownDirectionReversed(value: Boolean) =
        putBoolean(ReadingPreferenceKeys.CROWN_REVERSED, value)

    fun adjustTouchSensitivity(direction: Int): Int {
        val next = (read().touchSensitivity + direction.coerceIn(-1, 1) * TOUCH_STEP)
            .coerceIn(TOUCH_MIN, TOUCH_MAX)
        putInt(ReadingPreferenceKeys.TOUCH_SENSITIVITY, next)
        return next
    }

    fun fontName(value: Int): String = readingFontName(value)

    private fun autoSpeed(prefs: SharedPreferences): Int {
        val stored = prefs.getInt(ReadingPreferenceKeys.AUTO_SPEED, AUTO_SPEED_DEFAULT)
        val migrated = if (stored <= 5) 60 + (stored.coerceAtLeast(1) - 1) * 40 else stored
        if (migrated != stored) {
            // 迁移本身不是业务写入；放在同一把锁内，避免并发读到半迁移值。
            prefs.edit().putInt(ReadingPreferenceKeys.AUTO_SPEED, migrated).apply()
        }
        return migrated.coerceIn(AUTO_SPEED_MIN, AUTO_SPEED_MAX)
    }

    private fun dpi(prefs: SharedPreferences): Int {
        val dpi = prefs.getInt(ReadingPreferenceKeys.DPI, 0)
        if (dpi > 0) return dpi.coerceIn(DPI_MIN, DPI_MAX)
        val oldScale = prefs.getInt(ReadingPreferenceKeys.LEGACY_UI_SCALE, 100)
        return Math.round(DPI_BASE * oldScale / 100f).coerceIn(DPI_MIN, DPI_MAX)
    }

    private fun putInt(key: String, value: Int) = access.apply { it.putInt(key, value) }
    private fun putBoolean(key: String, value: Boolean) = access.apply { it.putBoolean(key, value) }

    companion object {
        const val DPI_MIN = 240
        const val DPI_MAX = 440
        const val DPI_BASE = 320
        const val DPI_STEP = 20
        const val AUTO_SPEED_MIN = 20
        const val AUTO_SPEED_MAX = 400
        const val AUTO_SPEED_STEP = 20
        const val HAPTIC_STEP = 10
        const val HAPTIC_MIN = 10
        const val HAPTIC_MAX = 100
        const val TOUCH_MIN = 50
        const val TOUCH_MAX = 200
        const val TOUCH_STEP = 10

        private const val AUTO_SPEED_DEFAULT = 120
        private const val CROWN_MIN = 10
        private const val CROWN_MAX = 200
        private const val CROWN_DEFAULT = 100
        private const val CROWN_STEP = 10
        private const val HAPTIC_DEFAULT = 60
    }
}

/** 字体名是界面文案，不依赖 SharedPreferences；旧 Prefs 门面也委托这里。 */
internal fun readingFontName(value: Int): String = when (value) {
    0 -> "系统"
    2 -> "宋体"
    else -> "黑体"
}
