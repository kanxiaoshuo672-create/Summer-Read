package com.dsh.watchreader;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 每本书最多 50 个书签，按章节/字符偏移去重并排序。 */
public final class Bookmarks {
    private Bookmarks() {}

    public static final int MAX = Limits.MAX_BOOKMARKS;
    private static final int NEAR = 20;

    public static List<Bookmark> list(Context c, String book) {
        List<Bookmark> out = new ArrayList<Bookmark>();
        try {
            JSONArray a = new JSONArray(Prefs.bookmarksJson(c, book));
            for (int i = 0; i < a.length() && out.size() < MAX; i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                int ch = o.optInt("ch", -1);
                int off = o.optInt("of", -1);
                int pc = o.optInt("pc", 0);
                String ti = o.optString("ti", "");
                String sn = o.optString("sn", "");
                long at = o.optLong("at", 0L);
                if (ch < 0 || off < 0) continue;
                if (ti.length() > Limits.MAX_BOOKMARK_TITLE) ti = ti.substring(0, Limits.MAX_BOOKMARK_TITLE);
                if (sn.length() > Limits.MAX_BOOKMARK_SNIPPET) sn = sn.substring(0, Limits.MAX_BOOKMARK_SNIPPET);
                out.add(new Bookmark(ch, off, pc, ti, sn, at));
            }
        } catch (Exception ignored) {
        }
        sort(out);
        return out;
    }

    public static int count(Context c, String book) {
        return list(c, book).size();
    }

    public static boolean hasNear(Context c, String book, int chapter, int offset) {
        for (Bookmark b : list(c, book)) {
            if (b.chapter == chapter && Math.abs(b.offset - offset) <= NEAR) return true;
        }
        return false;
    }

    public static boolean add(Context c, String book, Bookmark b) {
        List<Bookmark> list = list(c, book);
        for (Bookmark x : list) {
            if (x.chapter == b.chapter && Math.abs(x.offset - b.offset) <= NEAR) return false;
        }
        if (list.size() >= MAX) return false;
        list.add(b);
        save(c, book, list);
        return true;
    }

    public static void remove(Context c, String book, int chapter, int offset) {
        List<Bookmark> list = list(c, book);
        for (int i = list.size() - 1; i >= 0; i--) {
            Bookmark b = list.get(i);
            if (b.chapter == chapter && b.offset == offset) list.remove(i);
        }
        save(c, book, list);
    }

    public static void clear(Context c, String book) {
        Prefs.clearBookmarks(c, book);
    }

    private static void save(Context c, String book, List<Bookmark> list) {
        sort(list);
        JSONArray a = new JSONArray();
        try {
            for (Bookmark b : list) {
                JSONObject o = new JSONObject();
                o.put("ch", b.chapter);
                o.put("of", b.offset);
                o.put("pc", b.percent);
                o.put("ti", b.title);
                o.put("sn", b.snippet);
                o.put("at", b.createdAt);
                a.put(o);
            }
        } catch (Exception ignored) {
        }
        Prefs.setBookmarksJson(c, book, a.toString());
    }

    private static void sort(List<Bookmark> list) {
        Collections.sort(list, new Comparator<Bookmark>() {
            @Override
            public int compare(Bookmark a, Bookmark b) {
                if (a.chapter != b.chapter) return a.chapter - b.chapter;
                if (a.offset != b.offset) return a.offset - b.offset;
                return a.createdAt < b.createdAt ? -1 : (a.createdAt == b.createdAt ? 0 : 1);
            }
        });
    }
}
