package com.dsh.watchreader;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/** 阅读设置与进度的持久化。 */
public final class Prefs {
    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("reader", Context.MODE_PRIVATE);
    }

    public static boolean onboardingDone(Context c) { return sp(c).getBoolean("onboardingDone", false); }
    public static void finishOnboarding(Context c) { sp(c).edit().putBoolean("onboardingDone", true).apply(); }

    public static int fontSize(Context c) { return sp(c).getInt("font", 14); }
    public static void setFontSize(Context c, int v) { sp(c).edit().putInt("font", v).apply(); }

    /** 行距百分比，120 表示 1.2 倍。 */
    public static int lineSpacing(Context c) { return sp(c).getInt("line", 170); }
    public static void setLineSpacing(Context c, int v) { sp(c).edit().putInt("line", v).apply(); }

    public static int theme(Context c) { return sp(c).getInt("theme", 4); }
    public static void setTheme(Context c, int v) { sp(c).edit().putInt("theme", v).apply(); }

    public static final int STYLE_M3E = 0;
    public static final int STYLE_MIUIX = 1;

    /** 设计风格，独立于配色主题；默认保留 M3E。 */
    public static int style(Context c) { return sp(c).getInt("style", STYLE_M3E); }
    public static void setStyle(Context c, int v) {
        sp(c).edit().putInt("style", v == STYLE_MIUIX ? STYLE_MIUIX : STYLE_M3E).apply();
    }

    /** 点按上下半屏翻页，默认开。 */
    public static boolean tapToPage(Context c) { return sp(c).getBoolean("tapPage", true); }
    public static void setTapToPage(Context c, boolean v) { sp(c).edit().putBoolean("tapPage", v).apply(); }

    /** 震动反馈，默认开；强度 10–100。 */
    public static boolean hapticsEnabled(Context c) { return sp(c).getBoolean("haptics", true); }
    public static void setHapticsEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("haptics", v).apply();
    }

    public static int hapticStrength(Context c) {
        return Math.max(HAPTIC_MIN, Math.min(HAPTIC_MAX, sp(c).getInt("hapticStrength", HAPTIC_DEFAULT)));
    }
    public static void setHapticStrength(Context c, int v) {
        sp(c).edit().putInt("hapticStrength", Math.max(HAPTIC_MIN, Math.min(HAPTIC_MAX, v))).apply();
    }

    /** 排版净化：段首缩进 2 字。 */
    public static boolean cleanText(Context c) { return sp(c).getBoolean("clean", true); }
    public static void setCleanText(Context c, boolean v) { sp(c).edit().putBoolean("clean", v).apply(); }

    /** 0 系统 1 黑体 2 宋体。 */
    public static int fontFace(Context c) { return sp(c).getInt("fontface", 1); }
    public static void setFontFace(Context c, int v) { sp(c).edit().putInt("fontface", v).apply(); }

    public static String fontName(int v) {
        return v == 0 ? "系统" : v == 2 ? "宋体" : "黑体";
    }

    static final int AUTO_SPEED_MIN = 20, AUTO_SPEED_MAX = 400, AUTO_SPEED_STEP = 20;
    private static final int AUTO_SPEED_DEFAULT = 120;
    private static final int CROWN_MIN = 10, CROWN_MAX = 200, CROWN_DEFAULT = 100, CROWN_STEP = 10;
    static final int HAPTIC_STEP = 10;
    private static final int HAPTIC_MIN = 10, HAPTIC_MAX = 100, HAPTIC_DEFAULT = 60;

    /** 自动滚动速度，单位 px/s。旧版本存的是 1..5 档，这里自动换算。 */
    public static int autoSpeed(Context c) {
        int v = sp(c).getInt("autospeed", AUTO_SPEED_DEFAULT);
        if (v <= 5) {
            v = 60 + (Math.max(1, v) - 1) * 40;
            sp(c).edit().putInt("autospeed", v).apply();
        }
        return Math.max(AUTO_SPEED_MIN, Math.min(AUTO_SPEED_MAX, v));
    }

    public static void setAutoSpeed(Context c, int v) {
        sp(c).edit().putInt("autospeed", Math.max(AUTO_SPEED_MIN, Math.min(AUTO_SPEED_MAX, v))).apply();
    }

    public static boolean adjustAutoSpeed(Context c, int steps) {
        int previous = autoSpeed(c);
        int next = (int) Math.max(AUTO_SPEED_MIN, Math.min(AUTO_SPEED_MAX, previous + (long) steps * AUTO_SPEED_STEP));
        if (previous == next) return false;
        setAutoSpeed(c, next);
        return true;
    }

    /** Crown scrolling multiplier in percent (50-200, default 100). */
    public static int crownSensitivity(Context c) {
        return Math.max(CROWN_MIN, Math.min(CROWN_MAX, sp(c).getInt("crownSensitivity", CROWN_DEFAULT)));
    }

    public static void adjustCrownSensitivity(Context c, int direction) {
        int value = crownSensitivity(c) + Integer.signum(direction) * CROWN_STEP;
        sp(c).edit().putInt("crownSensitivity", Math.max(CROWN_MIN, Math.min(CROWN_MAX, value))).apply();
    }

    public static void setCrownSensitivity(Context c, int value) {
        sp(c).edit().putInt("crownSensitivity", Math.max(CROWN_MIN, Math.min(CROWN_MAX, value))).apply();
    }

    public static boolean crownDirectionReversed(Context c) {
        return sp(c).getBoolean("crownDirectionReversed", false);
    }

    public static void setCrownDirectionReversed(Context c, boolean reversed) {
        sp(c).edit().putBoolean("crownDirectionReversed", reversed).apply();
    }

    /** Normalize hardware-dependent rotary spikes and apply the user's direction preference. */
    public static float crownDelta(Context c, float delta) {
        float bounded = Math.max(-1f, Math.min(1f, delta));
        return crownDirectionReversed(c) ? -bounded : bounded;
    }

    /** Small, predictable movement per rotary event, in dp before device density scaling. */
    public static float crownScrollDp(Context c, float delta) {
        return crownDelta(c, delta) * (crownSensitivity(c) / 100f) * 8f;
    }

    /** Touch scroll gain, independent of crown and tap/long-press thresholds. */
    public static int touchSensitivity(Context c) {
        return Math.max(50, Math.min(200, sp(c).getInt("touchSensitivity", 100)));
    }

    public static float touchGain(Context c) { return touchSensitivity(c) / 100f; }

    public static void adjustTouchSensitivity(Context c, int direction) {
        int value = touchSensitivity(c) + Integer.signum(direction) * 10;
        sp(c).edit().putInt("touchSensitivity", Math.max(50, Math.min(200, value))).apply();
    }

    public static void setTouchSensitivity(Context c, int value) {
        sp(c).edit().putInt("touchSensitivity", Math.max(50, Math.min(200, value))).apply();
    }

    /** 界面缩放百分比，100 为标准。 */
    // 应用内有效 DPI：基准 320，旧版的 uiScale 会自动换算迁移
    public static final int DPI_MIN = 240;
    public static final int DPI_MAX = 440;
    public static final int DPI_BASE = 320;
    public static final int DPI_STEP = 20;

    public static int dpi(Context c) {
        int d = sp(c).getInt("dpi", 0);
        if (d > 0) return Math.max(DPI_MIN, Math.min(DPI_MAX, d));
        int old = sp(c).getInt("uiscale", 100);
        return Math.max(DPI_MIN, Math.min(DPI_MAX, Math.round(DPI_BASE * old / 100f)));
    }

    public static void setDpi(Context c, int v) {
        sp(c).edit().putInt("dpi", Math.max(DPI_MIN, Math.min(DPI_MAX, v))).apply();
    }

    /** -1 表示跟随系统。 */
    public static int brightness(Context c) { return sp(c).getInt("bright", -1); }
    public static void setBrightness(Context c, int v) { sp(c).edit().putInt("bright", v).apply(); }

    public static int progress(Context c, String key) { return sp(c).getInt("p:" + key, 0); }
    public static void setProgress(Context c, String key, int offset) {
        sp(c).edit().putInt("p:" + key, offset).apply();
    }

    public static boolean readingActive(Context c) { return sp(c).getBoolean("reading", false); }
    public static void setReadingActive(Context c, boolean v) { sp(c).edit().putBoolean("reading", v).apply(); }

    // ---- 阅读时长（秒） ----
    private static final String DAY_PREFIX = "d:";

    public static int bookSeconds(Context c, String book) {
        return sp(c).getInt("sec:" + book, 0);
    }

    public static int totalSeconds(Context c) {
        return sp(c).getInt("sec_total", 0);
    }

    /** 阅读时长备份：当前保存的每日秒数（日期 → 秒）。 */
    public static Map<String, Integer> dayStats(Context c) {
        Map<String, Integer> out = new LinkedHashMap<String, Integer>();
        for (Map.Entry<String, ?> e : sp(c).getAll().entrySet()) {
            String key = e.getKey();
            if (!key.startsWith(DAY_PREFIX) || !(e.getValue() instanceof Integer)) continue;
            String date = key.substring(DAY_PREFIX.length());
            int v = (Integer) e.getValue();
            if (!date.isEmpty() && v >= 0) out.put(date, v);
        }
        return out;
    }

    /** 阅读时长备份：每本书累计秒数（书名 → 秒）。 */
    public static Map<String, Integer> bookStats(Context c) {
        Map<String, Integer> out = new LinkedHashMap<String, Integer>();
        for (Map.Entry<String, ?> e : sp(c).getAll().entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("sec:") || !(e.getValue() instanceof Integer)) continue;
            String book = key.substring(4);
            int v = (Integer) e.getValue();
            if (!book.isEmpty() && v >= 0) out.put(book, v);
        }
        return out;
    }

    /** 用备份覆盖全部阅读时长数据；返回前会清掉旧的每日/单书/总计。 */
    public static void replaceReadingStats(Context c, Map<String, Integer> days,
                                           Map<String, Integer> books, int total) {
        SharedPreferences.Editor e = sp(c).edit();
        for (String key : sp(c).getAll().keySet()) {
            if (key.startsWith(DAY_PREFIX) || key.startsWith("sec:")) e.remove(key);
        }
        e.remove("sec_total");
        for (Map.Entry<String, Integer> x : days.entrySet()) {
            e.putInt(DAY_PREFIX + x.getKey(), Math.max(0, x.getValue()));
        }
        for (Map.Entry<String, Integer> x : books.entrySet()) {
            e.putInt("sec:" + x.getKey(), Math.max(0, x.getValue()));
        }
        e.putInt("sec_total", Math.max(0, total));
        e.apply();
    }

    /** 某个本地日期（yyyy-MM-dd）的阅读秒数。 */
    public static int daySeconds(Context c, String dateKey) {
        return sp(c).getInt(DAY_PREFIX + dateKey, 0);
    }

    public static int todaySeconds(Context c) {
        return daySeconds(c, ReadingDays.todayKey());
    }

    /** 周一至周日七天的阅读秒数。 */
    public static int[] weekSecondsByDay(Context c) {
        String[] keys = ReadingDays.weekKeys();
        int[] out = new int[7];
        for (int i = 0; i < keys.length; i++) out[i] = daySeconds(c, keys[i]);
        return out;
    }

    public static int weekSeconds(Context c) {
        int[] days = weekSecondsByDay(c);
        int sum = 0;
        for (int v : days) sum += v;
        return sum;
    }

    /** 兼容旧调用：无法确定会话起点时，按「刚刚结束的一段时长」回推起点。 */
    public static void addReading(Context c, String book, int seconds) {
        addReading(c, book, seconds, System.currentTimeMillis() - seconds * 1000L);
    }

    /**
     * 累积一段阅读：单事务写入书籍、总计与每日时长。
     *
     * [startWallMs] 是这段阅读开始的本地墙钟时刻；跨零点时会按自然日拆开，
     * 因此睡前读到 0 点后的时长不会整段算到第二天。
     */
    public static void addReading(Context c, String book, int seconds, long startWallMs) {
        if (seconds <= 0) return;
        long now = System.currentTimeMillis();
        if (startWallMs <= 0 || startWallMs > now) {
            startWallMs = now - seconds * 1000L;
        }
        LinkedHashMap<String, Integer> parts = ReadingDays.split(startWallMs, seconds);
        SharedPreferences.Editor e = sp(c).edit();
        e.putInt("sec:" + book, bookSeconds(c, book) + seconds);
        e.putInt("sec_total", totalSeconds(c) + seconds);
        for (Map.Entry<String, Integer> part : parts.entrySet()) {
            String key = part.getKey();
            e.putInt(DAY_PREFIX + key, daySeconds(c, key) + part.getValue());
        }
        pruneDays(c, e);
        e.apply();
    }

    /** 只保留最近 30 天的每日时长，避免日期键无限累积。 */
    private static void pruneDays(Context c, SharedPreferences.Editor e) {
        String cutoff = ReadingDays.cutoffKey(ReadingDays.KEEP_DAYS);
        for (String key : sp(c).getAll().keySet()) {
            if (!key.startsWith(DAY_PREFIX)) continue;
            String date = key.substring(DAY_PREFIX.length());
            if (date.compareTo(cutoff) < 0) e.remove(key);
        }
    }

    public static String duration(int seconds) {
        if (seconds <= 0) return "0分";
        if (seconds < 60) return "不足1分";
        int m = seconds / 60;
        if (m < 60) return m + "分";
        return (m / 60) + "h" + (m % 60) + "分";
    }

    /**
     * 统计卡片用的紧凑写法：不足 1 分写 <1分；满 1 小时用 h 记，
     * 分钟补两位（2h05、12h30），避免三列数值在小屏上互相挤占。
     */
    public static String durationShort(int seconds) {
        if (seconds <= 0) return "0分";
        if (seconds < 60) return "<1分";
        int m = seconds / 60;
        if (m < 60) return m + "分";
        int h = m / 60;
        int rest = m % 60;
        if (rest == 0) return h + "h";
        return h + "h" + (rest < 10 ? "0" : "") + rest;
    }

    public static String lastBook(Context c) { return sp(c).getString("lastbook", null); }
    public static void setLastBook(Context c, String name) { sp(c).edit().putString("lastbook", name).apply(); }
    public static void clearLastBook(Context c) { sp(c).edit().remove("lastbook").apply(); }

    public static int chapter(Context c, String key) { return sp(c).getInt("ch:" + key, 0); }
    public static int offset(Context c, String key) { return sp(c).getInt("of:" + key, 0); }

    public static void setPos(Context c, String key, int chapter, int offset, int percent) {
        sp(c).edit().putInt("ch:" + key, chapter)
                .putInt("of:" + key, offset)
                .putInt("pc:" + key, percent)
                .putLong("t:" + key, System.currentTimeMillis())
                .apply();
    }

    public static int percent(Context c, String key) { return sp(c).getInt("pc:" + key, 0); }
    public static void setPercent(Context c, String key, int v) { sp(c).edit().putInt("pc:" + key, v).apply(); }

    /** 书架置顶：置顶书排在最近阅读之前。 */
    public static boolean pinned(Context c, String key) { return sp(c).getBoolean("pin:" + key, false); }
    public static void setPinned(Context c, String key, boolean v) {
        sp(c).edit().putBoolean("pin:" + key, v).apply();
    }

    /** 最近阅读到的章节标题，用于书架卡片副标题。 */
    public static String lastChapterTitle(Context c, String key) {
        return sp(c).getString("ct:" + key, "");
    }
    public static void setLastChapterTitle(Context c, String key, String title) {
        sp(c).edit().putString("ct:" + key, title == null ? "" : title).apply();
    }

    /** 每本书的书签 JSON 数组，格式由 Bookmarks 维护。 */
    public static String bookmarksJson(Context c, String key) {
        return sp(c).getString("bm:" + key, "[]");
    }
    public static void setBookmarksJson(Context c, String key, String json) {
        sp(c).edit().putString("bm:" + key, json == null ? "[]" : json).apply();
    }
    public static void clearBookmarks(Context c, String key) {
        sp(c).edit().remove("bm:" + key).apply();
    }

    public static long lastRead(Context c, String key) { return sp(c).getLong("t:" + key, 0); }
    public static void setLastRead(Context c, String key, long t) {
        sp(c).edit().putLong("t:" + key, t).apply();
    }
}
