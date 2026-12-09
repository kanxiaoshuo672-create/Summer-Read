package com.dsh.watchreader.repository

import android.content.Context
import com.dsh.watchreader.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ReadingSettings(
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
) {
    val touchGain get() = touchSensitivity / 100f

    fun crownDelta(delta: Float): Float = delta.coerceIn(-1f, 1f) * if (crownDirectionReversed) -1 else 1
    fun crownScrollDp(delta: Float): Float = crownDelta(delta) * (crownSensitivity / 100f) * 8f
}

internal class SettingsRepository private constructor(private val app: Context) {
    private val mutableState = MutableStateFlow(read())
    val state = mutableState.asStateFlow()
    val current get() = state.value

    private fun read() = ReadingSettings(
        Prefs.fontSize(app), Prefs.lineSpacing(app), Prefs.theme(app), Prefs.dpi(app), Prefs.fontFace(app),
        Prefs.cleanText(app), Prefs.brightness(app), Prefs.tapToPage(app), Prefs.hapticsEnabled(app),
        Prefs.hapticStrength(app), Prefs.autoSpeed(app), Prefs.crownSensitivity(app),
        Prefs.crownDirectionReversed(app), Prefs.touchSensitivity(app),
    )

    private fun change(action: () -> Unit) {
        action()
        mutableState.value = read()
    }

    fun setFontSize(value: Int) = change { Prefs.setFontSize(app, value) }
    fun setLineSpacing(value: Int) = change { Prefs.setLineSpacing(app, value) }
    fun setTheme(value: Int) = change { Prefs.setTheme(app, value) }
    fun setDpi(value: Int) = change { Prefs.setDpi(app, value) }
    fun setFontFace(value: Int) = change { Prefs.setFontFace(app, value) }
    fun setCleanText(value: Boolean) = change { Prefs.setCleanText(app, value) }
    fun setBrightness(value: Int) = change { Prefs.setBrightness(app, value) }
    fun setTapToPage(value: Boolean) = change { Prefs.setTapToPage(app, value) }
    fun setHapticsEnabled(value: Boolean) = change { Prefs.setHapticsEnabled(app, value) }
    fun setHapticStrength(value: Int) = change { Prefs.setHapticStrength(app, value) }
    fun setAutoSpeed(value: Int) = change { Prefs.setAutoSpeed(app, value) }
    fun adjustAutoSpeed(steps: Int) = change { Prefs.adjustAutoSpeed(app, steps) }
    fun adjustCrownSensitivity(direction: Int) = change { Prefs.adjustCrownSensitivity(app, direction) }
    fun setCrownDirectionReversed(value: Boolean) = change { Prefs.setCrownDirectionReversed(app, value) }
    fun adjustTouchSensitivity(direction: Int) = change { Prefs.adjustTouchSensitivity(app, direction) }

    companion object {
        @Volatile private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository = instance ?: synchronized(this) {
            instance ?: SettingsRepository(context.applicationContext).also { instance = it }
        }
    }
}
