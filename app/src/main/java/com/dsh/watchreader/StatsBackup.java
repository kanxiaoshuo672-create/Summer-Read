package com.dsh.watchreader;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 阅读时长备份：JSON（可恢复）/ CSV（可查看）。
 *
 * 数据范围：每日最近 30 天、每本书累计、总计。恢复会覆盖当前这三类数据，
 * 不碰书籍文件、阅读位置和设置。
 */
public final class StatsBackup {
    private StatsBackup() {}

    public static final int FORMAT = 1;
    private static final int MAX_BOOK_SECONDS = Integer.MAX_VALUE;

    public static class Result {
        public final boolean ok;
        public final int days;
        public final int books;
        public final String message;

        Result(boolean ok, int days, int books, String message) {
            this.ok = ok;
            this.days = days;
            this.books = books;
            this.message = message;
        }
    }

    private static Result fail(String message) {
        return new Result(false, 0, 0, message);
    }

    private static Result success(int days, int books) {
        return new Result(true, days, books, "已恢复 " + days + " 天 / " + books + " 本书");
    }

    public static String exportJson(Context c) throws Exception {
        Map<String, Integer> days = Prefs.dayStats(c);
        Map<String, Integer> books = Prefs.bookStats(c);
        JSONObject root = new JSONObject();
        root.put("app", "Summer Read");
        root.put("format", FORMAT);
        root.put("exportedAt", System.currentTimeMillis());
        root.put("exportedAtText", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
        root.put("totalSeconds", Prefs.totalSeconds(c));
        JSONArray da = new JSONArray();
        for (Map.Entry<String, Integer> e : new java.util.TreeMap<String, Integer>(days).entrySet()) {
            JSONObject o = new JSONObject();
            o.put("date", e.getKey());
            o.put("seconds", e.getValue());
            da.put(o);
        }
        root.put("days", da);
        JSONArray ba = new JSONArray();
        for (Map.Entry<String, Integer> e : new java.util.TreeMap<String, Integer>(books).entrySet()) {
            JSONObject o = new JSONObject();
            o.put("name", e.getKey());
            o.put("seconds", e.getValue());
            ba.put(o);
        }
        root.put("books", ba);
        return root.toString(2);
    }

    public static String exportCsv(Context c) {
        Map<String, Integer> days = Prefs.dayStats(c);
        Map<String, Integer> books = Prefs.bookStats(c);
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF');
        sb.append("type,name,seconds,duration\r\n");
        sb.append("total,,").append(Prefs.totalSeconds(c)).append(',')
                .append(Prefs.duration(Prefs.totalSeconds(c))).append("\r\n");
        for (Map.Entry<String, Integer> e : new java.util.TreeMap<String, Integer>(days).entrySet()) {
            sb.append("day,").append(csv(e.getKey())).append(',').append(e.getValue()).append(',')
                    .append(Prefs.duration(e.getValue())).append("\r\n");
        }
        for (Map.Entry<String, Integer> e : new java.util.TreeMap<String, Integer>(books).entrySet()) {
            sb.append("book,").append(csv(e.getKey())).append(',').append(e.getValue()).append(',')
                    .append(Prefs.duration(e.getValue())).append("\r\n");
        }
        return sb.toString();
    }

    private static String csv(String s) {
        if (s == null) return "";
        String q = s.replace("\"", "\"\"");
        return "\"" + q + "\"";
    }

    /**
     * 导出到手表下载目录（MediaStore）。失败时退回应用私有 backup 目录。
     * 返回值是给用户看的路径。
     */
    public static String exportToDownload(Context c) throws Exception {
        String json = exportJson(c);
        String name = "SummerRead-阅读时长-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".json";
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, "application/json");
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SummerRead");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri != null) {
                OutputStream out = null;
                try {
                    out = c.getContentResolver().openOutputStream(uri);
                    if (out == null) throw new Exception("无法打开下载文件");
                    out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.flush();
                } finally {
                    if (out != null) try { out.close(); } catch (Exception ignored) { }
                }
                v.clear();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                c.getContentResolver().update(uri, v, null, null);
                return "Download/SummerRead/" + name;
            }
        } catch (Exception ignored) {
        }
        File dir = new File(c.getExternalFilesDir(null), "backup");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建备份目录");
        File f = new File(dir, name);
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            out.close();
        }
        return f.getAbsolutePath();
    }

    public static Result restoreJson(Context c, String text) {
        if (text == null) return fail("文件为空");
        if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > Limits.MAX_STATS_BACKUP_BYTES) {
            return fail("备份文件过大");
        }
        try {
            JSONObject root = new JSONObject(text);
            if (!Integer.valueOf(FORMAT).equals(root.opt("format"))) return fail("不是 Summer Read 的阅读时长备份");
            JSONArray da = root.getJSONArray("days");
            JSONArray ba = root.getJSONArray("books");
            if (da.length() > Limits.MAX_STATS_DAYS || ba.length() > Limits.MAX_STATS_BOOKS) return fail("备份数据过多");
            Map<String, Integer> days = new LinkedHashMap<String, Integer>();
            Map<String, Integer> books = new LinkedHashMap<String, Integer>();
            for (int i = 0; i < da.length(); i++) {
                JSONObject o = da.getJSONObject(i);
                Object key = o.get("date");
                int sec = seconds(o, "seconds", Limits.MAX_STATS_DAY_SECONDS);
                if (!(key instanceof String) || !validDate((String) key) || days.containsKey(key)) {
                    return fail("备份中的日期无效或重复");
                }
                days.put((String) key, sec);
            }
            for (int i = 0; i < ba.length(); i++) {
                JSONObject o = ba.getJSONObject(i);
                Object key = o.get("name");
                int sec = seconds(o, "seconds", MAX_BOOK_SECONDS);
                if (!(key instanceof String) || !validBookName((String) key) || books.containsKey(key)) {
                    return fail("备份中的书名无效或重复");
                }
                books.put((String) key, sec);
            }
            if (days.isEmpty() && books.isEmpty()) return fail("备份里没有阅读时长");
            int total = seconds(root, "totalSeconds", Integer.MAX_VALUE);
            Prefs.replaceReadingStats(c, days, books, total);
            return success(days.size(), books.size());
        } catch (Exception e) {
            return fail("备份文件格式不正确");
        }
    }

    private static int seconds(JSONObject o, String key, int max) throws JSONException {
        Object value = o.get(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) {
            throw new JSONException("时长必须是整数");
        }
        long n = ((Number) value).longValue();
        if (n < 0 || n > max) throw new JSONException("时长超出范围");
        return (int) n;
    }

    private static boolean validDate(String s) {
        if (s == null || !s.matches("\\d{4}-\\d{2}-\\d{2}")) return false;
        try {
            java.time.LocalDate.parse(s);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean validBookName(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == '\t' || ch < 0x20) return false;
        }
        return true;
    }
}
