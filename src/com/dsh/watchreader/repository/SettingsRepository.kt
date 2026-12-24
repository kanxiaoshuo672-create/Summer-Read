package com.dsh.watchreader.repository

import kotlinx.coroutines.flow.asStateFlow
import android.content.Context
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.preferences.SettingsDataStore
import kotlinx.coroutines.flow.MutableStateFlow

internal data class ReadingSettings(
    val fontSize: Int,
    val lineSpacing: Int,
    val theme: Int,
    val dpi: Int,
    val fontFace: Int,
    val cleanText: Boolean,
    val pureReading: Boolean,
    val brightness: Int,
    val tapToPage: Boolean,
    val hapticsEnabled: Boolean,
    val hapticStrength: Int,
    val autoSpeed: Int,
    val crownSensitivity: Int,
    val crownDirectionReversed: Boolean,
    val touchSensitivity: Int,
    val txtChapterLimit: Int = SettingsDataStore.TXT_CHAPTER_DEFAULT,
    val recentOnTop: Boolean = false,
    val shelfSortMode: Int = 0,
) {
    val touchGain get() = touchSensitivity / 100f

    fun crownDelta(delta: Float): Float = delta.coerceIn(-1f, 1f) * if (crownDirectionReversed) -1 else 1
    fun crownScrollDp(delta: Float): Float = crownDelta(delta) * (crownSensitivity / 100f) * 8f
}

internal class SettingsRepository private constructor(context: Context) : ReaderSettings {
    private val data: SettingsDataStore = ReaderStores(context).settings
    private val mutableState = MutableStateFlow(read())
    val state = mutableState.asStateFlow()
    override val current get() = state.value

    private fun read(): ReadingSettings {
        val value = data.read()
        return ReadingSettings(
            value.fontSize, value.lineSpacing, value.theme, value.dpi, value.fontFace,
            value.cleanText, value.pureReading, value.brightness, value.tapToPage, value.hapticsEnabled,
            value.hapticStrength, value.autoSpeed, value.crownSensitivity,
            value.crownDirectionReversed, value.touchSensitivity, value.txtChapterLimit,
            value.recentOnTop, value.shelfSortMode,
        )
    }

    private fun change(action: () -> Unit) {
        action()
        mutableState.value = read()
    }

    override fun onboardingDone(): Boolean = data.read().onboardingDone
    override fun finishOnboarding() = change { data.setOnboardingDone(true) }

    fun setFontSize(value: Int) = change { data.setFontSize(value) }
    fun setLineSpacing(value: Int) = change { data.setLineSpacing(value) }
    fun setTheme(value: Int) = change { data.setTheme(value) }
    fun setDpi(value: Int) = change { data.setDpi(value) }
    fun setFontFace(value: Int) = change { data.setFontFace(value) }
    fun setCleanText(value: Boolean) = change { data.setCleanText(value) }
    fun setPureReading(value: Boolean) = change { data.setPureReading(value) }
    fun setRecentOnTop(value: Boolean) = change { data.setRecentOnTop(value) }
    fun setShelfSortMode(value: Int) = change { data.setShelfSortMode(value) }
    fun setBrightness(value: Int) = change { data.setBrightness(value) }
    fun setTapToPage(value: Boolean) = change { data.setTapToPage(value) }
    fun setHapticsEnabled(value: Boolean) = change { data.setHapticsEnabled(value) }
    fun setHapticStrength(value: Int) = change { data.setHapticStrength(value) }
    override fun setAutoSpeed(value: Int) = change { data.setAutoSpeed(value) }
    fun adjustAutoSpeed(steps: Int) = change { data.adjustAutoSpeed(steps) }
    fun adjustCrownSensitivity(direction: Int) = change { data.adjustCrownSensitivity(direction) }
    fun setCrownDirectionReversed(value: Boolean) = change { data.setCrownDirectionReversed(value) }
    fun adjustTouchSensitivity(direction: Int) = change { data.adjustTouchSensitivity(direction) }
    fun setTxtChapterLimit(value: Int) = change { data.setTxtChapterLimit(value) }

    /** 全量备份恢复写入设置后刷新内存状态；不重新构造单例。 */
    fun refreshFromStore() {
        mutableState.value = read()
    }

    companion object {
        @Volatile private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository = instance ?: synchronized(this) {
            instance ?: SettingsRepository(context.applicationContext).also { instance = it }
        }
    }
}
