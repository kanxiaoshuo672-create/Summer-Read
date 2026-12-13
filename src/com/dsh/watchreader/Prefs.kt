package com.dsh.watchreader

import com.dsh.watchreader.app.AppCompositionRoot
import com.dsh.watchreader.repository.ReaderRepository
import com.dsh.watchreader.data.preferences.SettingsDataStore
import com.dsh.watchreader.data.ReadingDuration
import android.content.Context
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.preferences.ReadingPreferenceKeys
import com.dsh.watchreader.data.preferences.readingFontName

/**
 * 旧版静态入口，保留二方调用和旧数据兼容。
 *
 * 新代码应依赖 data.preferences 下的 Store；本对象只做参数适配，不再直接
 * 操作 SharedPreferences；备份事务直接使用 PreferenceAccess。
 */
@Deprecated(
    message = "兼容旧调用；新代码请使用 ReaderRepository / ReaderStores / ReadingDuration",
    replaceWith = ReplaceWith("AppCompositionRoot(context).repository"),
)
object Prefs {
    const val DPI_MIN = com.dsh.watchreader.data.preferences.SettingsDataStore.DPI_MIN
    const val DPI_MAX = com.dsh.watchreader.data.preferences.SettingsDataStore.DPI_MAX
    const val DPI_BASE = com.dsh.watchreader.data.preferences.SettingsDataStore.DPI_BASE
    const val DPI_STEP = com.dsh.watchreader.data.preferences.SettingsDataStore.DPI_STEP

    internal const val AUTO_SPEED_MIN = com.dsh.watchreader.data.preferences.SettingsDataStore.AUTO_SPEED_MIN
    internal const val AUTO_SPEED_MAX = com.dsh.watchreader.data.preferences.SettingsDataStore.AUTO_SPEED_MAX
    internal const val AUTO_SPEED_STEP = com.dsh.watchreader.data.preferences.SettingsDataStore.AUTO_SPEED_STEP
    internal const val HAPTIC_STEP = com.dsh.watchreader.data.preferences.SettingsDataStore.HAPTIC_STEP

    internal const val DAY_PREFIX = ReadingPreferenceKeys.DAY_PREFIX
    internal const val BOOK_SECONDS_PREFIX = ReadingPreferenceKeys.BOOK_SECONDS_PREFIX
    internal const val TOTAL_SECONDS_KEY = ReadingPreferenceKeys.TOTAL_SECONDS

    private fun stores(c: Context?): ReaderStores = ReaderStores(checkNotNull(c).applicationContext)

    @JvmStatic
    fun onboardingDone(c: Context?): Boolean = stores(c).settings.read().onboardingDone

    @JvmStatic
    fun finishOnboarding(c: Context?) {
        stores(c).settings.setOnboardingDone()
    }

    @JvmStatic
    fun fontSize(c: Context?): Int = stores(c).settings.read().fontSize
    @JvmStatic
    fun setFontSize(c: Context?, v: Int) = stores(c).settings.setFontSize(v)
    @JvmStatic
    fun lineSpacing(c: Context?): Int = stores(c).settings.read().lineSpacing
    @JvmStatic
    fun setLineSpacing(c: Context?, v: Int) = stores(c).settings.setLineSpacing(v)
    @JvmStatic
    fun theme(c: Context?): Int = stores(c).settings.read().theme
    @JvmStatic
    fun setTheme(c: Context?, v: Int) = stores(c).settings.setTheme(v)
    @JvmStatic
    fun tapToPage(c: Context?): Boolean = stores(c).settings.read().tapToPage
    @JvmStatic
    fun setTapToPage(c: Context?, v: Boolean) = stores(c).settings.setTapToPage(v)
    @JvmStatic
    fun hapticsEnabled(c: Context?): Boolean = stores(c).settings.read().hapticsEnabled
    @JvmStatic
    fun setHapticsEnabled(c: Context?, v: Boolean) = stores(c).settings.setHapticsEnabled(v)
    @JvmStatic
    fun hapticStrength(c: Context?): Int = stores(c).settings.read().hapticStrength
    @JvmStatic
    fun setHapticStrength(c: Context?, v: Int) = stores(c).settings.setHapticStrength(v)
    @JvmStatic
    fun cleanText(c: Context?): Boolean = stores(c).settings.read().cleanText
    @JvmStatic
    fun setCleanText(c: Context?, v: Boolean) = stores(c).settings.setCleanText(v)
    @JvmStatic
    fun fontFace(c: Context?): Int = stores(c).settings.read().fontFace
    @JvmStatic
    fun setFontFace(c: Context?, v: Int) = stores(c).settings.setFontFace(v)
    @JvmStatic
    fun fontName(v: Int): String = readingFontName(v)

    @JvmStatic
    fun autoSpeed(c: Context?): Int = stores(c).settings.read().autoSpeed
    @JvmStatic
    fun setAutoSpeed(c: Context?, v: Int) = stores(c).settings.setAutoSpeed(v)
    @JvmStatic
    fun adjustAutoSpeed(c: Context?, steps: Int): Boolean = stores(c).settings.adjustAutoSpeed(steps)
    @JvmStatic
    fun crownSensitivity(c: Context?): Int = stores(c).settings.read().crownSensitivity
    @JvmStatic
    fun adjustCrownSensitivity(c: Context?, direction: Int) {
        stores(c).settings.adjustCrownSensitivity(direction)
    }
    @JvmStatic
    fun crownDirectionReversed(c: Context?): Boolean = stores(c).settings.read().crownDirectionReversed
    @JvmStatic
    fun setCrownDirectionReversed(c: Context?, reversed: Boolean) =
        stores(c).settings.setCrownDirectionReversed(reversed)

    @JvmStatic
    fun crownDelta(c: Context?, delta: Float): Float {
        val bounded = delta.coerceIn(-1f, 1f)
        return if (crownDirectionReversed(c)) -bounded else bounded
    }

    @JvmStatic
    fun crownScrollDp(c: Context?, delta: Float): Float =
        crownDelta(c, delta) * (crownSensitivity(c) / 100f) * 8f

    @JvmStatic
    fun touchSensitivity(c: Context?): Int = stores(c).settings.read().touchSensitivity
    @JvmStatic
    fun touchGain(c: Context?): Float = touchSensitivity(c) / 100f
    @JvmStatic
    fun adjustTouchSensitivity(c: Context?, direction: Int) {
        stores(c).settings.adjustTouchSensitivity(direction)
    }

    @JvmStatic
    fun dpi(c: Context?): Int = stores(c).settings.read().dpi
    @JvmStatic
    fun setDpi(c: Context?, v: Int) = stores(c).settings.setDpi(v)
    @JvmStatic
    fun brightness(c: Context?): Int = stores(c).settings.read().brightness
    @JvmStatic
    fun setBrightness(c: Context?, v: Int) = stores(c).settings.setBrightness(v)

    @JvmStatic
    fun progress(c: Context?, key: String?): Int = stores(c).progress.legacyOffset(checkNotNull(key))
    @JvmStatic
    fun setProgress(c: Context?, key: String?, offset: Int) =
        stores(c).progress.setLegacyOffset(checkNotNull(key), offset)

    @JvmStatic
    fun readingActive(c: Context?): Boolean = stores(c).sessions.isActive()
    @JvmStatic
    fun setReadingActive(c: Context?, v: Boolean) {
        val sessions = stores(c).sessions
        if (v) {
            sessions.lastBook()?.let { sessions.start(it) }
        } else {
            sessions.stop()
        }
    }

    @JvmStatic
    fun bookSeconds(c: Context?, book: String?): Int = stores(c).statistics.bookSeconds(checkNotNull(book))
    @JvmStatic
    fun totalSeconds(c: Context?): Int = stores(c).statistics.totalSeconds()
    @JvmStatic
    fun dayStats(c: Context?): MutableMap<String, Int> = LinkedHashMap(stores(c).statistics.dayStats())
    @JvmStatic
    fun bookStats(c: Context?): MutableMap<String, Int> = LinkedHashMap(stores(c).statistics.bookStats())

    @JvmStatic
    fun daySeconds(c: Context?, dateKey: String?): Int = stores(c).statistics.daySeconds(checkNotNull(dateKey))
    @JvmStatic
    fun todaySeconds(c: Context?): Int = stores(c).statistics.todaySeconds()
    @JvmStatic
    fun weekSecondsByDay(c: Context?): IntArray = stores(c).statistics.weekSecondsByDay().toIntArray()
    @JvmStatic
    fun weekSeconds(c: Context?): Int = weekSecondsByDay(c).sum()

    @JvmStatic
    fun addReading(c: Context?, book: String?, seconds: Int) =
        addReading(c, book, seconds, System.currentTimeMillis() - seconds * 1000L)

    @JvmStatic
    fun addReading(c: Context?, book: String?, seconds: Int, startWallMs: Long): Boolean =
        stores(c).statistics.recordReading(checkNotNull(book), seconds, startWallMs)

    @JvmStatic
    fun duration(seconds: Int): String = ReadingDuration.duration(seconds)

    @JvmStatic
    fun durationShort(seconds: Int): String = ReadingDuration.short(seconds)

    fun lastBook(c: Context?): String? = stores(c).sessions.lastBook()
    @JvmStatic
    fun setLastBook(c: Context?, name: String?) {
        val sessions = stores(c).sessions
        if (name == null) sessions.lastBook()?.let { sessions.clearResume(it) }
        else sessions.start(name)
    }
    @JvmStatic
    fun clearLastBook(c: Context?) {
        val sessions = stores(c).sessions
        sessions.lastBook()?.let { sessions.clearResume(it) }
    }

    @JvmStatic
    fun chapter(c: Context?, key: String?): Int = stores(c).progress.read(checkNotNull(key)).chapter
    @JvmStatic
    fun offset(c: Context?, key: String?): Int = stores(c).progress.read(checkNotNull(key)).offset

    @JvmStatic
    fun startReading(c: Context, name: String) {
        stores(c).sessions.start(name)
    }

    @JvmStatic
    fun clearResume(c: Context, name: String) {
        stores(c).sessions.clearResume(name)
    }

    @JvmStatic
    @JvmOverloads
    fun setPos(c: Context?, key: String?, chapter: Int, offset: Int, percent: Int, title: String? = null) {
        stores(c).progress.save(checkNotNull(key), chapter, offset, percent, title)
    }

    @JvmStatic
    fun percent(c: Context?, key: String?): Int = stores(c).progress.read(checkNotNull(key)).percent
    @JvmStatic
    fun setPercent(c: Context?, key: String?, v: Int) = stores(c).progress.setPercent(checkNotNull(key), v)

    @JvmStatic
    fun pinned(c: Context?, key: String?): Boolean = stores(c).shelf.pinned(checkNotNull(key))
    @JvmStatic
    fun setPinned(c: Context?, key: String?, v: Boolean) = stores(c).shelf.setPinned(checkNotNull(key), v)
    @JvmStatic
    fun lastChapterTitle(c: Context?, key: String?): String? =
        stores(c).progress.lastChapterTitle(checkNotNull(key))
    @JvmStatic
    fun setLastChapterTitle(c: Context?, key: String?, title: String?) =
        stores(c).progress.setLastChapterTitle(checkNotNull(key), title)

    @JvmStatic
    fun bookmarksJson(c: Context?, key: String?): String? =
        stores(c).access.read { it.getString(ReadingPreferenceKeys.BOOKMARK_PREFIX + key, "[]") }
    @JvmStatic
    fun setBookmarksJson(c: Context?, key: String?, json: String?) =
        stores(c).access.apply { it.putString(ReadingPreferenceKeys.BOOKMARK_PREFIX + key, json ?: "[]") }
    @JvmStatic
    fun clearBookmarks(c: Context?, key: String?) = stores(c).bookmarks.clear(checkNotNull(key))

    @JvmStatic
    fun lastRead(c: Context?, key: String?): Long = stores(c).progress.lastRead(checkNotNull(key))
    @JvmStatic
    fun setLastRead(c: Context?, key: String?, t: Long) {
        // 保留旧入口的单独写入语义；新代码应由 ReadingProgressStore.save 一并写。
        stores(c).access.apply { it.putLong(ReadingPreferenceKeys.LAST_READ_PREFIX + key, t) }
    }

}
