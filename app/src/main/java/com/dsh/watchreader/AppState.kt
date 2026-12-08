package com.dsh.watchreader

import android.content.Context
import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException

/** Compose 侧的应用设置镜像，写入仍落到 Prefs，保证与旧数据兼容。 */
class AppState(context: Context) {
    private val ctx = context.applicationContext

    var theme by mutableStateOf(Prefs.theme(ctx))
        private set
    var fontSize by mutableStateOf(Prefs.fontSize(ctx))
        private set
    var lineSpacing by mutableStateOf(Prefs.lineSpacing(ctx))
        private set
    var dpi by mutableStateOf(Prefs.dpi(ctx))
        private set
    var fontFace by mutableStateOf(Prefs.fontFace(ctx))
        private set
    var cleanText by mutableStateOf(Prefs.cleanText(ctx))
        private set
    var tapToPage by mutableStateOf(Prefs.tapToPage(ctx))
        private set
    var haptics by mutableStateOf(Prefs.hapticsEnabled(ctx))
        private set
    var hapticStrength by mutableStateOf(Prefs.hapticStrength(ctx))
        private set
    var brightness by mutableStateOf(Prefs.brightness(ctx))
        private set
    var autoSpeed by mutableStateOf(Prefs.autoSpeed(ctx))
        private set
    var crownSensitivity by mutableStateOf(Prefs.crownSensitivity(ctx))
        private set
    var crownReversed by mutableStateOf(Prefs.crownDirectionReversed(ctx))
        private set
    var touchSensitivity by mutableStateOf(Prefs.touchSensitivity(ctx))
        private set
    var onboardingDone by mutableStateOf(Prefs.onboardingDone(ctx))
        private set

    /** 书架内容变化信号，导入或删除后自增。 */
    var libraryVersion by mutableIntStateOf(0)
        private set

    fun touchLibrary() {
        libraryVersion++
    }

    fun setOnboardingDone() {
        onboardingDone = true
        Prefs.finishOnboarding(ctx)
    }

    fun updateTheme(value: Int) {
        theme = value
        Prefs.setTheme(ctx, value)
    }

    fun updateFontSize(value: Int) {
        fontSize = value.coerceIn(10, 32)
        Prefs.setFontSize(ctx, fontSize)
    }

    fun updateLineSpacing(value: Int) {
        lineSpacing = value.coerceIn(110, 240)
        Prefs.setLineSpacing(ctx, lineSpacing)
    }

    fun updateDpi(value: Int) {
        dpi = value.coerceIn(Prefs.DPI_MIN, Prefs.DPI_MAX)
        Prefs.setDpi(ctx, dpi)
    }

    fun updateFontFace(value: Int) {
        fontFace = value
        Prefs.setFontFace(ctx, value)
    }

    fun updateCleanText(value: Boolean) {
        cleanText = value
        Prefs.setCleanText(ctx, value)
    }

    fun updateTapToPage(value: Boolean) {
        tapToPage = value
        Prefs.setTapToPage(ctx, value)
    }

    fun updateHaptics(value: Boolean) {
        haptics = value
        Prefs.setHapticsEnabled(ctx, value)
    }

    fun updateHapticStrength(value: Int) {
        hapticStrength = value
        Prefs.setHapticStrength(ctx, value)
    }

    fun updateBrightness(value: Int) {
        brightness = value
        Prefs.setBrightness(ctx, value)
    }

    fun updateAutoSpeed(value: Int) {
        autoSpeed = value.coerceIn(Prefs.AUTO_SPEED_MIN, Prefs.AUTO_SPEED_MAX)
        Prefs.setAutoSpeed(ctx, autoSpeed)
    }

    fun adjustAutoSpeed(steps: Int) {
        if (Prefs.adjustAutoSpeed(ctx, steps)) autoSpeed = Prefs.autoSpeed(ctx)
    }

    fun updateCrownSensitivity(value: Int) {
        crownSensitivity = value.coerceIn(10, 200)
        Prefs.setCrownSensitivity(ctx, crownSensitivity)
    }

    fun updateCrownReversed(value: Boolean) {
        crownReversed = value
        Prefs.setCrownDirectionReversed(ctx, value)
    }

    fun updateTouchSensitivity(value: Int) {
        touchSensitivity = value.coerceIn(50, 200)
        Prefs.setTouchSensitivity(ctx, touchSensitivity)
    }

    fun applyBrightness(window: Window) {
        val params = window.attributes
        val value = brightness
        params.screenBrightness = if (value < 0) -1f else (value / 100f).coerceAtLeast(0.1f)
        window.attributes = params
    }

    fun tap() {
        if (haptics) Haptics.tick(ctx)
    }
}

object Books {
    fun dir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "books")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun list(context: Context): List<File> {
        val files = dir(context).listFiles() ?: return emptyList()
        return files.filter { it.isFile && it.name.run {
            endsWith(".txt", true) || endsWith(".epub", true)
        } }
    }

    fun title(file: File): String = file.name.substringBeforeLast('.')

    @Throws(IOException::class)
    fun open(file: File): Book =
        if (file.name.endsWith(".epub", true)) EpubBook(file) else TxtBook(file)
}
