package com.dsh.watchreader;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;

/**
 * 每日阅读时长的纯计算：本地日期键、跨零点拆分、本周七天。
 *
 * 日期键统一为本地时区 ISO "yyyy-MM-dd"，字符串序即时间序，可直接比较与裁剪。
 * 全部方法无副作用，时区 / 时点均可注入，便于在 JVM 上单独验证。
 */
final class ReadingDays {

    /** 每日时长最多保留的天数（含今天），防止 SharedPreferences 无界增长。 */
    static final int KEEP_DAYS = 30;

    private static final String[] WEEK_LABELS = {"一", "二", "三", "四", "五", "六", "日"};

    private ReadingDays() {}

    static ZoneId zone() {
        return ZoneId.systemDefault();
    }

    /** epoch 毫秒 → 本地日期键。 */
    static String key(long wallMs) {
        return key(wallMs, zone());
    }

    static String key(long wallMs, ZoneId z) {
        return Instant.ofEpochMilli(wallMs).atZone(z).toLocalDate().toString();
    }

    static String todayKey() {
        return LocalDate.now(zone()).toString();
    }

    /**
     * 把从 [startMs] 开始、持续 [seconds] 秒的一段阅读拆到它经过的每个本地自然日。
     * 返回的秒数之和严格等于 [seconds]（不足一秒的余量归入最后一天）。
     */
    static LinkedHashMap<String, Integer> split(long startMs, int seconds) {
        return split(startMs, seconds, zone());
    }

    static LinkedHashMap<String, Integer> split(long startMs, int seconds, ZoneId z) {
        LinkedHashMap<String, Integer> out = new LinkedHashMap<String, Integer>();
        if (seconds <= 0) return out;
        long endMs = startMs + seconds * 1000L;
        long cursor = startMs;
        int left = seconds;
        // 正常阅读最多跨 1～2 天；上限 4000 天只是防御异常时间戳导致的死循环
        for (int guard = 0; cursor < endMs && guard < 4000; guard++) {
            LocalDate day = Instant.ofEpochMilli(cursor).atZone(z).toLocalDate();
            long next = day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli();
            if (next <= cursor) next = cursor + 24L * 3600L * 1000L;
            long segEnd = Math.min(endMs, next);
            // 最后一段取剩余秒数，避免每段向下取整丢秒
            int part = segEnd >= endMs ? left : (int) ((segEnd - cursor) / 1000L);
            if (part > 0) {
                String k = day.toString();
                Integer old = out.get(k);
                out.put(k, old == null ? part : old + part);
                left -= part;
            }
            cursor = segEnd;
        }
        if (left > 0) {
            String k = key(endMs - 1, z);
            Integer old = out.get(k);
            out.put(k, old == null ? left : old + left);
        }
        return out;
    }

    /** 本周一至周日的日期键（周一为第一天）。 */
    static String[] weekKeys() {
        return weekKeys(System.currentTimeMillis(), zone());
    }

    static String[] weekKeys(long nowMs, ZoneId z) {
        LocalDate today = Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate();
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1L);
        String[] keys = new String[7];
        for (int i = 0; i < 7; i++) keys[i] = monday.plusDays(i).toString();
        return keys;
    }

    /** 今天在本周七天中的下标（0 = 周一）。 */
    static int todayIndex() {
        return todayIndex(System.currentTimeMillis(), zone());
    }

    static int todayIndex(long nowMs, ZoneId z) {
        return Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate().getDayOfWeek().getValue() - 1;
    }

    static String weekLabel(int index) {
        return WEEK_LABELS[Math.max(0, Math.min(6, index))];
    }

    /** 保留最近 [keepDays] 天时，小于该键的每日记录可以删除。 */
    static String cutoffKey(int keepDays) {
        return cutoffKey(System.currentTimeMillis(), keepDays, zone());
    }

    static String cutoffKey(long nowMs, int keepDays, ZoneId z) {
        LocalDate today = Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate();
        return today.minusDays(Math.max(0, keepDays - 1)).toString();
    }
}
