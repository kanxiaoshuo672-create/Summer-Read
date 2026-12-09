package com.dsh.watchreader

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.sign

/** 阅读设置与进度的持久化。 */
object Prefs {
    const val DPI_MIN = 240
    const val DPI_MAX = 440
    const val DPI_BASE = 320
    const val DPI_STEP = 20

    internal const val AUTO_SPEED_MIN = 20
    internal const val AUTO_SPEED_MAX = 400
    internal const val AUTO_SPEED_STEP = 20
    internal const val HAPTIC_STEP = 10

    private const val AUTO_SPEED_DEFAULT = 120
    private const val CROWN_MIN = 10
    private const val CROWN_MAX = 200
    private const val CROWN_DEFAULT = 100
    private const val CROWN_STEP = 10
    private const val HAPTIC_MIN = 10
    private const val HAPTIC_MAX = 100
    private const val HAPTIC_DEFAULT = 60
    internal const val DAY_PREFIX = "d:"
    internal const val BOOK_SECONDS_PREFIX = "sec:"
    internal const val TOTAL_SECONDS_KEY = "sec_total"

    private const val PREFS_NAME = "reader"

    private fun sp(c: Context?): SharedPreferences = c!!.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 仅供备份事务使用；与 addReading 共用同一个 monitor，保证快照/commit 不与会话写入交错。 */
    @JvmStatic
    internal fun readerPreferences(c: Context): SharedPreferences = sp(c)

    @JvmStatic
    fun onboardingDone(c: Context?): Boolean = sp(c).getBoolean("onboardingDone", false)

    @JvmStatic
    fun finishOnboarding(c: Context?) = sp(c).edit().putBoolean("onboardingDone", true).apply()

    @JvmStatic
    fun fontSize(c: Context?): Int = sp(c).getInt("font", 14)

    @JvmStatic
    fun setFontSize(c: Context?, v: Int) = sp(c).edit().putInt("font", v).apply()

    /** 行距百分比，120 表示 1.2 倍。 */
    @JvmStatic
    fun lineSpacing(c: Context?): Int = sp(c).getInt("line", 170)

    @JvmStatic
    fun setLineSpacing(c: Context?, v: Int) = sp(c).edit().putInt("line", v).apply()

    @JvmStatic
    fun theme(c: Context?): Int = sp(c).getInt("theme", 4)

    @JvmStatic
    fun setTheme(c: Context?, v: Int) = sp(c).edit().putInt("theme", v).apply()

    /** 点按上下半屏翻页，默认开。 */
    @JvmStatic
    fun tapToPage(c: Context?): Boolean = sp(c).getBoolean("tapPage", true)

    @JvmStatic
    fun setTapToPage(c: Context?, v: Boolean) = sp(c).edit().putBoolean("tapPage", v).apply()

    /** 震动反馈，默认开；强度 10–100。 */
    @JvmStatic
    fun hapticsEnabled(c: Context?): Boolean = sp(c).getBoolean("haptics", true)

    @JvmStatic
    fun setHapticsEnabled(c: Context?, v: Boolean) = sp(c).edit().putBoolean("haptics", v).apply()

    @JvmStatic
    fun hapticStrength(c: Context?): Int =
        sp(c).getInt("hapticStrength", HAPTIC_DEFAULT).coerceIn(HAPTIC_MIN, HAPTIC_MAX)

    @JvmStatic
    fun setHapticStrength(c: Context?, v: Int) =
        sp(c).edit().putInt("hapticStrength", v.coerceIn(HAPTIC_MIN, HAPTIC_MAX)).apply()

    /** 排版净化：段首缩进 2 字。 */
    @JvmStatic
    fun cleanText(c: Context?): Boolean = sp(c).getBoolean("clean", true)

    @JvmStatic
    fun setCleanText(c: Context?, v: Boolean) = sp(c).edit().putBoolean("clean", v).apply()

    /** 0 系统 1 黑体 2 宋体。 */
    @JvmStatic
    fun fontFace(c: Context?): Int = sp(c).getInt("fontface", 1)

    @JvmStatic
    fun setFontFace(c: Context?, v: Int) = sp(c).edit().putInt("fontface", v).apply()

    @JvmStatic
    fun fontName(v: Int): String = when (v) {
        0 -> "系统"
        2 -> "宋体"
        else -> "黑体"
    }

    /** 自动滚动速度，单位 px/s。旧版本存的是 1..5 档，这里自动换算。 */
    @JvmStatic
    fun autoSpeed(c: Context?): Int {
        var speed = sp(c).getInt("autospeed", AUTO_SPEED_DEFAULT)
        if (speed <= 5) {
            speed = 60 + (speed.coerceAtLeast(1) - 1) * 40
            sp(c).edit().putInt("autospeed", speed).apply()
        }
        return speed.coerceIn(AUTO_SPEED_MIN, AUTO_SPEED_MAX)
    }

    @JvmStatic
    fun setAutoSpeed(c: Context?, v: Int) =
        sp(c).edit().putInt("autospeed", v.coerceIn(AUTO_SPEED_MIN, AUTO_SPEED_MAX)).apply()

    @JvmStatic
    fun adjustAutoSpeed(c: Context?, steps: Int): Boolean {
        val previous = autoSpeed(c)
        val next = (previous + steps.toLong() * AUTO_SPEED_STEP)
            .coerceIn(AUTO_SPEED_MIN.toLong(), AUTO_SPEED_MAX.toLong()).toInt()
        if (previous == next) return false
        setAutoSpeed(c, next)
        return true
    }

    /** Crown scrolling multiplier in percent (10–200, default 100). */
    @JvmStatic
    fun crownSensitivity(c: Context?): Int =
        sp(c).getInt("crownSensitivity", CROWN_DEFAULT).coerceIn(CROWN_MIN, CROWN_MAX)

    @JvmStatic
    fun adjustCrownSensitivity(c: Context?, direction: Int) {
        val value = crownSensitivity(c) + direction.sign * CROWN_STEP
        sp(c).edit().putInt("crownSensitivity", value.coerceIn(CROWN_MIN, CROWN_MAX)).apply()
    }

    @JvmStatic
    fun crownDirectionReversed(c: Context?): Boolean = sp(c).getBoolean("crownDirectionReversed", false)

    @JvmStatic
    fun setCrownDirectionReversed(c: Context?, reversed: Boolean) =
        sp(c).edit().putBoolean("crownDirectionReversed", reversed).apply()

    /** Normalize hardware-dependent rotary spikes and apply the user's direction preference. */
    @JvmStatic
    fun crownDelta(c: Context?, delta: Float): Float {
        val bounded = delta.coerceIn(-1f, 1f)
        return if (crownDirectionReversed(c)) -bounded else bounded
    }

    /** Small, predictable movement per rotary event, in dp before device density scaling. */
    @JvmStatic
    fun crownScrollDp(c: Context?, delta: Float): Float = crownDelta(c, delta) * (crownSensitivity(c) / 100f) * 8f

    /** Touch scroll gain, independent of crown and tap/long-press thresholds. */
    @JvmStatic
    fun touchSensitivity(c: Context?): Int = sp(c).getInt("touchSensitivity", 100).coerceIn(50, 200)

    @JvmStatic
    fun touchGain(c: Context?): Float = touchSensitivity(c) / 100f

    @JvmStatic
    fun adjustTouchSensitivity(c: Context?, direction: Int) {
        val value = touchSensitivity(c) + direction.sign * 10
        sp(c).edit().putInt("touchSensitivity", value.coerceIn(50, 200)).apply()
    }

    /** 应用内有效 DPI：基准 320，旧版的 uiScale 会自动换算迁移。 */
    @JvmStatic
    fun dpi(c: Context?): Int {
        val dpi = sp(c).getInt("dpi", 0)
        if (dpi > 0) return dpi.coerceIn(DPI_MIN, DPI_MAX)
        val oldScale = sp(c).getInt("uiscale", 100)
        return Math.round(DPI_BASE * oldScale / 100f).coerceIn(DPI_MIN, DPI_MAX)
    }

    @JvmStatic
    fun setDpi(c: Context?, v: Int) = sp(c).edit().putInt("dpi", v.coerceIn(DPI_MIN, DPI_MAX)).apply()

    /** -1 表示跟随系统。 */
    @JvmStatic
    fun brightness(c: Context?): Int = sp(c).getInt("bright", -1)

    @JvmStatic
    fun setBrightness(c: Context?, v: Int) = sp(c).edit().putInt("bright", v).apply()

    @JvmStatic
    fun progress(c: Context?, key: String?): Int = sp(c).getInt("p:$key", 0)

    @JvmStatic
    fun setProgress(c: Context?, key: String?, offset: Int) = sp(c).edit().putInt("p:$key", offset).apply()

    @JvmStatic
    fun readingActive(c: Context?): Boolean = sp(c).getBoolean("reading", false)

    @JvmStatic
    fun setReadingActive(c: Context?, v: Boolean) = sp(c).edit().putBoolean("reading", v).apply()

    @JvmStatic
    fun bookSeconds(c: Context?, book: String?): Int = sp(c).getInt("$BOOK_SECONDS_PREFIX$book", 0)

    @JvmStatic
    fun totalSeconds(c: Context?): Int = sp(c).getInt(TOTAL_SECONDS_KEY, 0)

    /** 阅读时长备份：当前保存的每日秒数（日期 → 秒）。 */
    @JvmStatic
    fun dayStats(c: Context?): MutableMap<String, Int> = stats(c, DAY_PREFIX)

    /** 阅读时长备份：每本书累计秒数（书名 → 秒）。 */
    @JvmStatic
    fun bookStats(c: Context?): MutableMap<String, Int> = stats(c, BOOK_SECONDS_PREFIX)

    private fun stats(c: Context?, prefix: String): MutableMap<String, Int> {
        val result = LinkedHashMap<String, Int>()
        for ((key, value) in sp(c).all) {
            if (!key.startsWith(prefix) || value !is Int) continue
            val name = key.substring(prefix.length)
            if (name.isNotEmpty() && value >= 0) result[name] = value
        }
        return result
    }


    /** 某个本地日期（yyyy-MM-dd）的阅读秒数。 */
    @JvmStatic
    fun daySeconds(c: Context?, dateKey: String?): Int = sp(c).getInt("$DAY_PREFIX$dateKey", 0)

    @JvmStatic
    fun todaySeconds(c: Context?): Int = daySeconds(c, ReadingDays.todayKey())

    /** 周一至周日七天的阅读秒数。 */
    @JvmStatic
    fun weekSecondsByDay(c: Context?): IntArray {
        val days = IntArray(7)
        for ((index, key) in ReadingDays.weekKeys().withIndex()) days[index] = daySeconds(c, key)
        return days
    }

    @JvmStatic
    fun weekSeconds(c: Context?): Int = weekSecondsByDay(c).sum()

    /** 兼容旧调用：无法确定会话起点时，按「刚刚结束的一段时长」回推起点。 */
    @JvmStatic
    fun addReading(c: Context?, book: String?, seconds: Int) =
        addReading(c, book, seconds, System.currentTimeMillis() - seconds * 1000L)

    /** 累积一段阅读，跨零点时按自然日拆开，在同一事务中写入单书、总计与每日时长。 */
    @JvmStatic
    @Synchronized
    fun addReading(c: Context?, book: String?, seconds: Int, startWallMs: Long): Boolean {
        if (seconds <= 0) return true
        val now = System.currentTimeMillis()
        val start = if (startWallMs <= 0 || startWallMs > now) now - seconds * 1000L else startWallMs
        val parts = ReadingDays.split(start, seconds)
        val editor = sp(c).edit()
        editor.putInt("$BOOK_SECONDS_PREFIX$book", bookSeconds(c, book) + seconds)
        editor.putInt(TOTAL_SECONDS_KEY, totalSeconds(c) + seconds)
        for ((key, part) in parts) {
            editor.putInt("$DAY_PREFIX$key", daySeconds(c, key) + part)
        }
        pruneDays(c, editor)
        // checkpoint 需要可确认的落盘结果，避免备份/恢复读到只存在于内存的时长。
        return editor.commit()
    }

    /** 只保留最近 30 天的每日时长，避免日期键无限累积。 */
    private fun pruneDays(c: Context?, editor: SharedPreferences.Editor) {
        val cutoff = ReadingDays.cutoffKey(ReadingDays.KEEP_DAYS)
        for (key in sp(c).all.keys) {
            if (key.startsWith(DAY_PREFIX) && key.substring(DAY_PREFIX.length) < cutoff) editor.remove(key)
        }
    }

    @JvmStatic
    fun duration(seconds: Int): String {
        val minutes = seconds / 60
        return when {
            seconds <= 0 -> "0分"
            seconds < 60 -> "不足1分"
            minutes < 60 -> "${minutes}分"
            else -> "${minutes / 60}h${minutes % 60}分"
        }
    }

    /** 统计卡片用的紧凑写法：不足 1 分写 <1分；满 1 小时用 h，分钟补两位。 */
    @JvmStatic
    fun durationShort(seconds: Int): String {
        val minutes = seconds / 60
        val rest = minutes % 60
        return when {
            seconds <= 0 -> "0分"
            seconds < 60 -> "<1分"
            minutes < 60 -> "${minutes}分"
            rest == 0 -> "${minutes / 60}h"
            else -> "${minutes / 60}h${rest.toString().padStart(2, '0')}"
        }
    }

    @JvmStatic
    fun lastBook(c: Context?): String? = sp(c).getString("lastbook", null)

    @JvmStatic
    fun setLastBook(c: Context?, name: String?) = sp(c).edit().putString("lastbook", name).apply()

    @JvmStatic
    fun clearLastBook(c: Context?) = sp(c).edit().remove("lastbook").apply()

    @JvmStatic
    fun chapter(c: Context?, key: String?): Int = sp(c).getInt("ch:$key", 0)

    @JvmStatic
    fun offset(c: Context?, key: String?): Int = sp(c).getInt("of:$key", 0)

    @Synchronized
    fun startReading(c: Context, name: String) = sp(c).edit()
        .putString("lastbook", name).putBoolean("reading", true).apply()

    @Synchronized
    fun clearResume(c: Context, name: String) {
        if (lastBook(c) == name) sp(c).edit().remove("lastbook").putBoolean("reading", false).apply()
    }

    @JvmStatic
    @JvmOverloads
    fun setPos(c: Context?, key: String?, chapter: Int, offset: Int, percent: Int, title: String? = null) {
        val editor = sp(c).edit().putInt("ch:$key", chapter)
            .putInt("of:$key", offset)
            .putInt("pc:$key", percent)
            .putLong("t:$key", System.currentTimeMillis())
        if (title != null) editor.putString("ct:$key", title)
        editor.apply()
    }

    @JvmStatic
    fun percent(c: Context?, key: String?): Int = sp(c).getInt("pc:$key", 0)

    @JvmStatic
    fun setPercent(c: Context?, key: String?, v: Int) = sp(c).edit().putInt("pc:$key", v).apply()

    /** 书架置顶：置顶书排在最近阅读之前。 */
    @JvmStatic
    fun pinned(c: Context?, key: String?): Boolean = sp(c).getBoolean("pin:$key", false)

    @JvmStatic
    fun setPinned(c: Context?, key: String?, v: Boolean) = sp(c).edit().putBoolean("pin:$key", v).apply()

    /** 最近阅读到的章节标题，用于书架卡片副标题。 */
    @JvmStatic
    fun lastChapterTitle(c: Context?, key: String?): String? = sp(c).getString("ct:$key", "")

    @JvmStatic
    fun setLastChapterTitle(c: Context?, key: String?, title: String?) =
        sp(c).edit().putString("ct:$key", title.orEmpty()).apply()

    /** 每本书的书签 JSON 数组，格式由 Bookmarks 维护。 */
    @JvmStatic
    fun bookmarksJson(c: Context?, key: String?): String? = sp(c).getString("bm:$key", "[]")

    @JvmStatic
    fun setBookmarksJson(c: Context?, key: String?, json: String?) =
        sp(c).edit().putString("bm:$key", json ?: "[]").apply()

    @JvmStatic
    fun clearBookmarks(c: Context?, key: String?) = sp(c).edit().remove("bm:$key").apply()

    @JvmStatic
    fun lastRead(c: Context?, key: String?): Long = sp(c).getLong("t:$key", 0)

    @JvmStatic
    fun setLastRead(c: Context?, key: String?, t: Long) = sp(c).edit().putLong("t:$key", t).apply()
}
