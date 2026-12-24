package com.dsh.watchreader.data.preferences

import android.content.SharedPreferences
import com.dsh.watchreader.data.Limits

/** 备份恢复时由 SettingsDataStore 校验后得到的写入集合。 */
internal data class SettingsRestoreWrite(
    val puts: Map<String, Any>,
    val warnings: List<String>,
    val committed: Boolean = true,
) {
    val applied: Int get() = puts.size
}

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
        val pureReading: Boolean,
        val recentOnTop: Boolean,
        val shelfSortMode: Int,
        val brightness: Int,
        val tapToPage: Boolean,
        val hapticsEnabled: Boolean,
        val hapticStrength: Int,
        val autoSpeed: Int,
        val crownSensitivity: Int,
        val crownDirectionReversed: Boolean,
        val touchSensitivity: Int,
        val txtChapterLimit: Int,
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
            pureReading = prefs.getBoolean(ReadingPreferenceKeys.PURE_READING, false),
            recentOnTop = prefs.getBoolean(ReadingPreferenceKeys.RECENT_ON_TOP, false),
            shelfSortMode = prefs.getInt(ReadingPreferenceKeys.SHELF_SORT_MODE, 0)
                .coerceIn(SHELF_SORT_MIN, SHELF_SORT_MAX),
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
            txtChapterLimit = prefs.getInt(
                ReadingPreferenceKeys.TXT_CHAPTER_LIMIT,
                TXT_CHAPTER_DEFAULT,
            ).coerceIn(TXT_CHAPTER_MIN, TXT_CHAPTER_MAX),
        )
    }

    fun setOnboardingDone(done: Boolean = true) = putBoolean(ReadingPreferenceKeys.ONBOARDING_DONE, done)
    fun setFontSize(value: Int) = putInt(ReadingPreferenceKeys.FONT_SIZE, value)
    fun setLineSpacing(value: Int) = putInt(ReadingPreferenceKeys.LINE_SPACING, value)
    fun setTheme(value: Int) = putInt(ReadingPreferenceKeys.THEME, value)
    fun setDpi(value: Int) = putInt(ReadingPreferenceKeys.DPI, value.coerceIn(DPI_MIN, DPI_MAX))
    fun setFontFace(value: Int) = putInt(ReadingPreferenceKeys.FONT_FACE, value)
    fun setCleanText(value: Boolean) = putBoolean(ReadingPreferenceKeys.CLEAN_TEXT, value)
    fun setPureReading(value: Boolean) = putBoolean(ReadingPreferenceKeys.PURE_READING, value)
    fun setRecentOnTop(value: Boolean) = putBoolean(ReadingPreferenceKeys.RECENT_ON_TOP, value)
    fun setShelfSortMode(value: Int) =
        putInt(ReadingPreferenceKeys.SHELF_SORT_MODE, value.coerceIn(SHELF_SORT_MIN, SHELF_SORT_MAX))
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

    fun setTxtChapterLimit(value: Int) =
        putInt(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT, value.coerceIn(TXT_CHAPTER_MIN, TXT_CHAPTER_MAX))

    fun fontName(value: Int): String = readingFontName(value)

    /**
     * 备份用的规范化键值：迁移后的 DPI、自动滚动速度都取当前生效值，不把旧键
     * `uiscale` 或旧档位写进备份，避免迁移逻辑在另一台设备上再次猜测。
     */
    fun backupValues(): Map<String, Any> = access.read { prefs -> backupValues(prefs.all) }

    /**
     * 从已经取好的 reader 文件快照解析设置，避免备份时五次独立读锁读到不同时间点。
     * 旧键迁移只影响“读出来的有效值”，不会为了备份而修改磁盘。
     */
    fun backupValues(snapshot: Map<String, Any?>): Map<String, Any> {
        fun int(key: String, fallback: Int): Int = (snapshot[key] as? Int) ?: fallback
        fun bool(key: String, fallback: Boolean): Boolean = (snapshot[key] as? Boolean) ?: fallback
        val storedDpi = int(ReadingPreferenceKeys.DPI, 0)
        val dpi = if (storedDpi > 0) storedDpi.coerceIn(DPI_MIN, DPI_MAX) else {
            val oldScale = int(ReadingPreferenceKeys.LEGACY_UI_SCALE, 100)
            Math.round(DPI_BASE * oldScale / 100f).coerceIn(DPI_MIN, DPI_MAX)
        }
        val storedSpeed = int(ReadingPreferenceKeys.AUTO_SPEED, AUTO_SPEED_DEFAULT)
        val autoSpeed = (if (storedSpeed <= 5) 60 + (storedSpeed.coerceAtLeast(1) - 1) * 40 else storedSpeed)
            .coerceIn(AUTO_SPEED_MIN, AUTO_SPEED_MAX)
        return linkedMapOf(
            ReadingPreferenceKeys.FONT_SIZE to int(ReadingPreferenceKeys.FONT_SIZE, 14),
            ReadingPreferenceKeys.LINE_SPACING to int(ReadingPreferenceKeys.LINE_SPACING, 170),
            ReadingPreferenceKeys.THEME to int(ReadingPreferenceKeys.THEME, 4),
            ReadingPreferenceKeys.DPI to dpi,
            ReadingPreferenceKeys.FONT_FACE to int(ReadingPreferenceKeys.FONT_FACE, 1),
            ReadingPreferenceKeys.CLEAN_TEXT to bool(ReadingPreferenceKeys.CLEAN_TEXT, true),
            ReadingPreferenceKeys.PURE_READING to bool(ReadingPreferenceKeys.PURE_READING, false),
            ReadingPreferenceKeys.RECENT_ON_TOP to bool(ReadingPreferenceKeys.RECENT_ON_TOP, false),
            ReadingPreferenceKeys.SHELF_SORT_MODE to int(ReadingPreferenceKeys.SHELF_SORT_MODE, 0)
                .coerceIn(SHELF_SORT_MIN, SHELF_SORT_MAX),
            ReadingPreferenceKeys.BRIGHTNESS to int(ReadingPreferenceKeys.BRIGHTNESS, -1),
            ReadingPreferenceKeys.TAP_TO_PAGE to bool(ReadingPreferenceKeys.TAP_TO_PAGE, true),
            ReadingPreferenceKeys.HAPTICS to bool(ReadingPreferenceKeys.HAPTICS, true),
            ReadingPreferenceKeys.HAPTIC_STRENGTH to int(ReadingPreferenceKeys.HAPTIC_STRENGTH, HAPTIC_DEFAULT)
                .coerceIn(HAPTIC_MIN, HAPTIC_MAX),
            ReadingPreferenceKeys.AUTO_SPEED to autoSpeed,
            ReadingPreferenceKeys.CROWN_SENSITIVITY to int(ReadingPreferenceKeys.CROWN_SENSITIVITY, CROWN_DEFAULT)
                .coerceIn(CROWN_MIN, CROWN_MAX),
            ReadingPreferenceKeys.CROWN_REVERSED to bool(ReadingPreferenceKeys.CROWN_REVERSED, false),
            ReadingPreferenceKeys.TOUCH_SENSITIVITY to int(ReadingPreferenceKeys.TOUCH_SENSITIVITY, 100)
                .coerceIn(TOUCH_MIN, TOUCH_MAX),
            ReadingPreferenceKeys.TXT_CHAPTER_LIMIT to int(
                ReadingPreferenceKeys.TXT_CHAPTER_LIMIT,
                TXT_CHAPTER_DEFAULT,
            ).coerceIn(TXT_CHAPTER_MIN, TXT_CHAPTER_MAX),
        )
    }

    /**
     * 校验备份里的设置。未知键、类型不符或版本新增字段都不会写盘；合法键按范围
     * 夹紧并写入，避免把越界值直接交给界面或阅读引擎。只覆盖备份中出现的键，
     * 旧备份缺少的新设置保留本机值。
     */
    fun prepareRestore(values: Map<String, Any?>): SettingsRestoreWrite {
        val puts = LinkedHashMap<String, Any>()
        val warnings = ArrayList<String>()
        fun int(key: String, min: Int, max: Int) {
            if (!values.containsKey(key)) return
            val raw = values[key]
            if (raw is Int) {
                val next = raw.coerceIn(min, max)
                puts[key] = next
                if (next != raw) warnings.add("设置 $key=$raw 超出范围，已按 $next 恢复")
            } else if (raw is Long && raw in min.toLong()..max.toLong()) {
                puts[key] = raw.toInt()
            } else {
                warnings.add("设置 $key 类型或范围无效，已保本机值")
            }
        }
        fun bool(key: String) {
            val raw = values[key] ?: return
            if (raw is Boolean) puts[key] = raw
            else warnings.add("设置 $key 类型无效，已保留本机值")
        }
        int(ReadingPreferenceKeys.FONT_SIZE, 8, 40)
        int(ReadingPreferenceKeys.LINE_SPACING, 100, 300)
        int(ReadingPreferenceKeys.THEME, 0, 4)
        int(ReadingPreferenceKeys.DPI, DPI_MIN, DPI_MAX)
        int(ReadingPreferenceKeys.FONT_FACE, 0, 2)
        bool(ReadingPreferenceKeys.CLEAN_TEXT)
        bool(ReadingPreferenceKeys.PURE_READING)
        bool(ReadingPreferenceKeys.RECENT_ON_TOP)
        int(ReadingPreferenceKeys.SHELF_SORT_MODE, SHELF_SORT_MIN, SHELF_SORT_MAX)
        int(ReadingPreferenceKeys.BRIGHTNESS, -1, 100)
        bool(ReadingPreferenceKeys.TAP_TO_PAGE)
        bool(ReadingPreferenceKeys.HAPTICS)
        int(ReadingPreferenceKeys.HAPTIC_STRENGTH, HAPTIC_MIN, HAPTIC_MAX)
        int(ReadingPreferenceKeys.AUTO_SPEED, AUTO_SPEED_MIN, AUTO_SPEED_MAX)
        int(ReadingPreferenceKeys.CROWN_SENSITIVITY, CROWN_MIN, CROWN_MAX)
        bool(ReadingPreferenceKeys.CROWN_REVERSED)
        int(ReadingPreferenceKeys.TOUCH_SENSITIVITY, TOUCH_MIN, TOUCH_MAX)
        int(ReadingPreferenceKeys.TXT_CHAPTER_LIMIT, TXT_CHAPTER_MIN, TXT_CHAPTER_MAX)
        return SettingsRestoreWrite(puts, warnings)
    }

    fun restore(values: Map<String, Any?>): SettingsRestoreWrite {
        val write = prepareRestore(values)
        if (write.puts.isEmpty()) return write
        val committed = access.transaction { _, editor ->
            for ((key, value) in write.puts) {
                when (value) {
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                }
            }
        }
        return write.copy(committed = committed)
    }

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
        const val SHELF_SORT_MIN = 0
        const val SHELF_SORT_MAX = 3
        const val TOUCH_MIN = 50
        const val TOUCH_MAX = 200
        const val TOUCH_STEP = 10
        const val TXT_CHAPTER_MIN = Limits.TXT_CHAPTER_CHARS_MIN
        const val TXT_CHAPTER_MAX = Limits.TXT_CHAPTER_CHARS_MAX
        const val TXT_CHAPTER_DEFAULT = Limits.TXT_CHAPTER_CHARS_DEFAULT
        const val TXT_CHAPTER_STEP = Limits.TXT_CHAPTER_CHARS_STEP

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
