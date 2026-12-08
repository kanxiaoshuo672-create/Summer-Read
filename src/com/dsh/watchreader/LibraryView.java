package com.dsh.watchreader;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import github.summer_moon.dsh.R;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.text.TextPaint;
import android.view.MotionEvent;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import android.widget.Toast;

/** 书架：M3E 大标题、顶栏书签/统计/设置/导入、带进度条的书卡。 */
public class LibraryView extends Screen {

    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint item = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint action = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint value = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cardRect = new RectF();

    private final List<File> all = new ArrayList<File>();
    private final List<File> books = new ArrayList<File>();
    private final Handler handler = new Handler();

    private float rowH, listTop, listBottom;
    private int scroll;
    private float tabScroll;
    private float downX, downY;
    private boolean dragged, horizontal, downInTabs;
    private static final int[] TABS = {R.string.all_books, 0, R.string.bookmarks, R.string.statistics, R.string.settings, R.string.import_books};
    private static final String SHELF_PREFS = "library_view_options";
    private static final String SEARCH_KEY = "library_view_search_query";
    private static final String ORDER_KEY = "library_view_custom_order";
    private final List<String> customOrder = new ArrayList<String>();
    private File movingBook;
    private float movingY;
    private boolean movingPinned;
    private final Paint dragPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable autoScroll = new Runnable() {
        @Override
        public void run() {
            if (movingBook == null) return;
            int delta = dragScrollDelta();
            int previous = scroll;
            scroll = Math.max(0, Math.min(maxScroll(), scroll + delta));
            if (scroll != previous) {
                moveBookAt(movingY);
                saveScrollAnchor();
                invalidate();
            }
            if (delta != 0 && scroll != previous) handler.postDelayed(this, 32);
        }
    };
    private String searchQuery = "";
    private Dialog shelfDialog;
    private float tabMax;
    private float tabLeft, tabRight;
    private int downIndex = -1;
    private Runnable longPress;
    private final List<RectF> tabRects = new ArrayList<RectF>();
    private final RectF pinRect = new RectF();
    private final RectF deleteRect = new RectF();
    private final RectF emptyRect = new RectF();
    private final RectF importRect = new RectF();
    private String deleteArmed;
    private final Runnable clearDelete = new Runnable() {
        @Override
        public void run() {
            deleteArmed = null;
            invalidate();
        }
    };

    public LibraryView(MainActivity a) {
        super(a);
        searchQuery = shelfPreferences().getString(SEARCH_KEY, "");
        try {
            JSONArray saved = new JSONArray(shelfPreferences().getString(ORDER_KEY, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                Object entry = saved.opt(i);
                if (entry instanceof String && !customOrder.contains((String) entry)) {
                    customOrder.add((String) entry);
                }
            }
        } catch (JSONException ignored) {
            // A damaged order falls back to filename order.
        }
        float d = Ui.unit(a);
        rowH = (Ui.isMiuix(a) ? 96 : 98) * d;
        listTop = 83 * d;
        title.setTextSize(Ui.sp(a, 19));
        title.setTypeface(Ui.TITLE_FACE);
        item.setTextSize(Ui.sp(a, Ui.T_BODY));
        item.setTypeface(Ui.TITLE_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        value.setTextSize(Ui.sp(a, 10));
        value.setTypeface(Ui.LABEL_FACE);
        action.setTextSize(Ui.sp(a, 9.5f));
        action.setTypeface(Ui.isMiuix(a) ? Ui.LABEL_FACE : Ui.BODY_FACE);
    }

    private SharedPreferences shelfPreferences() {
        return act.getSharedPreferences(SHELF_PREFS, Context.MODE_PRIVATE);
    }

    private void reload() {
        all.clear();
        File dir = MainActivity.booksDir(act);
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (!f.isFile()) continue;
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith(".txt") || n.endsWith(".epub")) all.add(f);
            }
        }
        final Map<String, Integer> ranks = new HashMap<String, Integer>();
        for (int i = 0; i < customOrder.size(); i++) ranks.put(customOrder.get(i), i);
        final Map<String, Boolean> pinned = new HashMap<String, Boolean>();
        for (File file : all) pinned.put(file.getName(), Prefs.pinned(act, file.getName()));
        Collections.sort(all, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                boolean pa = Boolean.TRUE.equals(pinned.get(a.getName()));
                boolean pb = Boolean.TRUE.equals(pinned.get(b.getName()));
                if (pa != pb) return pa ? -1 : 1;
                Integer ra = ranks.get(a.getName()), rb = ranks.get(b.getName());
                int ia = ra == null ? Integer.MAX_VALUE : ra;
                int ib = rb == null ? Integer.MAX_VALUE : rb;
                if (ia != ib) return ia < ib ? -1 : 1;
                return 0;
            }
        });
        Map<String, Boolean> present = new HashMap<String, Boolean>();
        for (File f : all) present.put(f.getName(), Boolean.TRUE);
        boolean orderChanged = false;
        for (int i = customOrder.size() - 1; i >= 0; i--) {
            if (!present.containsKey(customOrder.get(i))) {
                customOrder.remove(i);
                orderChanged = true;
            }
        }
        Map<String, Boolean> ordered = new HashMap<String, Boolean>();
        for (String name : customOrder) ordered.put(name, Boolean.TRUE);
        for (File f : all) {
            String name = f.getName();
            if (!ordered.containsKey(name)) {
                customOrder.add(name);
                ordered.put(name, Boolean.TRUE);
                orderChanged = true;
            }
        }
        if (orderChanged) persistCustomOrder();
        books.clear();
        String query = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) books.addAll(all);
        else for (File f : all) {
            String name = f.getName();
            int dot = name.lastIndexOf('.');
            String title = dot > 0 ? name.substring(0, dot) : name;
            if (title.toLowerCase(Locale.ROOT).contains(query)) books.add(f);
        }
        int anchor = searchQuery.isEmpty() ? books.indexOf(act.libraryAnchor) : -1;
        scroll = !searchQuery.isEmpty() ? 0
                : (anchor >= 0 ? Math.round((anchor + act.libraryAnchorFraction) * rowH) : act.libraryScroll);
        if (books.isEmpty()) scroll = 0;
        clampScroll();
    }

    @Override
    public void onShown() {
        reload();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        listBottom = h - Ui.dp(act, 16);
        clampScroll();
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Ui.unit(act);
        float pad = 16 * d;
        title.setColor(t[1]);
        item.setColor(t[1]);
        small.setColor(t[2]);

        boolean mi = Ui.isMiuix(act);
        title.setTextSize(19 * d);
        small.setTextSize(10.5f * d);
        small.setTypeface(Ui.LABEL_FACE);
        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        float headingY = baseline(title, 19 * d);
        float summaryY = baseline(small, 38 * d);
        float left = Math.max(contentInset(d), roundInset(headingY + title.getFontMetrics().top, d));
        String summary = searchQuery.isEmpty()
                ? books.size() + (mi ? " 本 · " : " 本 · 累计 ") + Prefs.durationShort(Prefs.totalSeconds(act))
                : books.size() + "/" + all.size() + " 本 · 搜索：" + searchQuery;
        float summaryInset = Math.max(contentInset(d), roundInset(summaryY + small.getFontMetrics().top, d));
        if (mi) summaryInset = Math.max(left, summaryInset);
        String heading = ellipsis(act.getString(R.string.library), getWidth() - 2 * left, title);
        String shown = ellipsis(summary, getWidth() - 2 * summaryInset, small);
        c.drawText(heading, mi ? left : (getWidth() - title.measureText(heading)) / 2f, headingY, title);
        c.drawText(shown, mi ? summaryInset : (getWidth() - small.measureText(shown)) / 2f, summaryY, small);

        c.save();
        c.clipRect(0, listTop, getWidth(), listBottom);
        if (books.isEmpty()) {
            drawEmpty(c, t, d, pad);
        } else {
            int first = Math.max(0, (int) Math.floor(scroll / rowH) - 1);
            int last = Math.min(books.size() - 1,
                    (int) Math.ceil((scroll + listBottom - listTop) / rowH) + 1);
            float y = listTop - scroll + first * rowH;
            for (int i = first; i <= last; i++, y += rowH) {
                File f = books.get(i);
                drawBook(c, t, d, pad, f, i, y);
                if (f.equals(movingBook)) {
                    dragPaint.setColor(Ui.withAlpha(t[Ui.C_PRIMARY], 45));
                    c.drawRoundRect(8 * d, y, getWidth() - 8 * d, y + rowH,
                            10 * d, 10 * d, dragPaint);
                    dragPaint.setColor(t[Ui.C_PRIMARY]);
                    c.drawRect(8 * d, y, 11 * d, y + rowH, dragPaint);
                }
            }
        }
        if (movingBook != null) {
            float feedbackY = Math.max(listTop + 12 * d, Math.min(listBottom - 12 * d, movingY));
            dragPaint.setColor(t[Ui.C_PRIMARY]);
            c.drawCircle(getWidth() - 18 * d, feedbackY, 5 * d, dragPaint);
        }
        c.restore();

        drawTabs(c, t, d, pad);
        Ui.drawScrollBlur(c, 0, listTop, getWidth(), listBottom, t[0],
                scroll, maxScroll(), Ui.scrollBlurEdge(act));
    }

    private static float baseline(Paint p, float centerY) {
        return centerY - (p.ascent() + p.descent()) / 2f;
    }

    private float roundInset(float y, float d) {
        float width = getWidth();
        float height = getHeight();
        if (width <= 0 || height <= 0) return 0;
        return Math.max(0, Math.min(width / 2f, Ui.roundScreenInset(width, height, y, 2 * d)));
    }

    private float contentInset(float d) {
        return Math.max(24 * d, roundInset(49 * d, d));
    }

    private float bandInset(float top, float bottom, float d) {
        top = Math.max(top, listTop);
        bottom = Math.min(bottom, listBottom);
        if (top >= bottom) return getWidth() / 2f;
        return Math.max(0, Math.max(contentInset(d), Math.max(roundInset(top, d), roundInset(bottom, d))));
    }

    private void drawBook(Canvas c, int[] t, float d, float pad, File f, int index, float y) {
        if (Ui.isMiuix(act)) drawMiuixBook(c, t, d, f, index, y);
        else drawM3Book(c, t, d, f, index, y);
    }

    private void drawM3Book(Canvas c, int[] t, float d, File f, int index, float y) {
        float left = 8 * d, right = getWidth() - 8 * d;
        float top = y, bottom = y + rowH;
        card.setColor(t[Ui.C_SURFACE_LOW]);
        cardRect.set(left, top, right, bottom);
        Ui.drawSurface(act, c, cardRect, card, index == 0, index == books.size() - 1);
        if (index < books.size() - 1) {
            accent.setColor(Ui.withAlpha(t[Ui.C_OUTLINE], 55));
            c.drawRect(left + 16 * d, bottom - Math.max(1f, d * .5f), right - 16 * d, bottom, accent);
        }
        c.save();
        c.clipRect(left, top, right, bottom);
        String name = f.getName();
        boolean epub = name.toLowerCase(java.util.Locale.ROOT).endsWith(".epub");
        String fmt = epub ? "EPUB" : "TXT";
        drawBookHeading(c, t, d, top + 20 * d, name, fmt, true);
        int pctValue = Math.max(0, Math.min(100, Prefs.percent(act, name)));
        String chapter = chapterOf(name, pctValue);
        small.setTextSize(Ui.sp(act, 10));
        small.setTypeface(Ui.BODY_FACE);
        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        float chapterBand = top + 47 * d;
        float chapterLeft = bandInset(chapterBand + small.ascent(), chapterBand + small.descent(), d);
        float chapterRight = getWidth() - chapterLeft;
        c.drawText(ellipsis(chapter, chapterRight - chapterLeft, small), chapterLeft, chapterBand, small);

        float barT = top + 52 * d, barB = top + 56 * d;
        float barL = bandInset(barT, barB, d), barR = getWidth() - barL;
        int trackColor = Ui.withAlpha(t[Ui.C_OUTLINE], 70);
        int fillColor = t[Ui.C_PRIMARY];
        Ui.drawProgressBar(act, c, barL, barT, barR, barB, pctValue / 100f, trackColor, fillColor);

        RectF pin = new RectF(), del = new RectF();
        actionRects(index, pin, del);
        drawM3Chip(c, t, d, pin, Prefs.pinned(act, name) ? "取消置顶" : "置顶", false);
        drawM3Chip(c, t, d, del, name.equals(deleteArmed) ? "确认删除" : "删除",
                name.equals(deleteArmed));
        small.setTextSize(Ui.sp(act, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        value.setTextSize(Ui.sp(act, 10));
        c.restore();
    }

    private void drawMiuixBook(Canvas c, int[] t, float d, File f, int index, float y) {
        float left = 14 * d, right = getWidth() - 14 * d;
        float top = y + 2 * d, bottom = y + rowH - 2 * d;
        card.setColor(Ui.cardColor(act, t));
        c.drawRoundRect(left, top, right, bottom, Ui.cardRadius(act), Ui.cardRadius(act), card);
        c.save();
        c.clipRect(left, top, right, bottom);
        String name = f.getName();
        boolean epub = name.toLowerCase(java.util.Locale.ROOT).endsWith(".epub");
        String fmt = epub ? "EPUB" : "TXT";
        int pctValue = Math.max(0, Math.min(100, Prefs.percent(act, name)));
        drawBookHeading(c, t, d, top + 18 * d, name, fmt, false);
        String chapter = chapterOf(name, pctValue);
        small.setTextSize(Ui.sp(act, 10));
        small.setTypeface(Ui.BODY_FACE);
        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        float chapterBand = top + 40 * d;
        float chapterLeft = bandInset(chapterBand + small.ascent(), chapterBand + small.descent(), d);
        c.drawText(ellipsis(chapter, getWidth() - 2 * chapterLeft, small),
                chapterLeft, chapterBand, small);

        float barT = top + 48 * d, barB = top + 52 * d;
        float barL = bandInset(barT, barB, d), barR = getWidth() - barL;
        int trackColor = Ui.withAlpha(t[Ui.C_OUTLINE], 70);
        int fillColor = t[Ui.C_PRIMARY];
        Ui.drawProgressBar(act, c, barL, barT, barR, barB, pctValue / 100f, trackColor, fillColor);

        RectF pin = new RectF(), del = new RectF();
        actionRects(index, pin, del);
        action.setTextSize(Ui.sp(act, 9.5f));
        action.setTypeface(Ui.LABEL_FACE);
        action.setColor(t[Ui.C_PRIMARY]);
        String pinText = Prefs.pinned(act, name) ? "取消置顶" : "置顶";
        drawActionLabel(c, pin, pinText);
        action.setColor(name.equals(deleteArmed) ? t[Ui.C_ERROR] : t[Ui.C_PRIMARY]);
        drawActionLabel(c, del, name.equals(deleteArmed) ? "确认删除" : "删除");
        c.restore();
    }

    private void drawBookHeading(Canvas c, int[] t, float d, float cy, String name, String format, boolean tile) {
        item.setTextSize((tile ? 14.5f : 14f) * d);
        item.setColor(t[Ui.C_ON_SURFACE]);
        small.setTextSize(8.5f * d);
        small.setTypeface(Ui.LABEL_FACE);
        value.setTextSize(11.5f * d);
        value.setColor(t[Ui.C_PRIMARY]);
        float half = Math.max(tile ? 16 * d : 0, (item.descent() - item.ascent()) / 2f);
        float left = bandInset(cy - half, cy + half, d), right = getWidth() - left;
        float width = right - left;
        String titleText = titleWithoutExt(name);
        float titleSpace = Math.min(item.measureText(titleText), 4 * item.getTextSize());
        int percent = Math.max(0, Math.min(100, Prefs.percent(act, name)));
        String progress = percent == 0 ? "未读" : percent + "%";
        float pctWidth = value.measureText(progress), gap = 5 * d;
        float tagWidth = tile ? 32 * d : small.measureText(format);
        if (width >= titleSpace + tagWidth + gap) {
            if (tile) {
                boolean epub = format.equals("EPUB");
                chip.setColor(t[epub ? Ui.C_TERTIARY_CONTAINER : Ui.C_SECONDARY_CONTAINER]);
                c.drawRoundRect(left, cy - half, left + tagWidth, cy + half, 10 * d, 10 * d, chip);
                small.setColor(t[epub ? Ui.C_ON_TERTIARY_CONTAINER : Ui.C_ON_SECONDARY_CONTAINER]);
            } else small.setColor(t[Ui.C_PRIMARY]);
            c.drawText(format, left + (tagWidth - small.measureText(format)) / 2f, baseline(small, cy), small);
            left += tagWidth + gap;
        }
        if (right - left >= titleSpace + pctWidth + gap) {
            c.drawText(progress, right - pctWidth, baseline(value, cy), value);
            right -= pctWidth + gap;
        }
        c.drawText(ellipsis(titleText, right - left, item), left, baseline(item, cy), item);
    }

    private void drawActionLabel(Canvas c, RectF r, String text) {
        if (!r.isEmpty()) c.drawText(text, r.centerX() - action.measureText(text) / 2f,
                baseline(action, r.centerY()), action);
    }

    private void drawM3Chip(Canvas c, int[] t, float d, RectF r, String label, boolean danger) {
        if (r.isEmpty()) return;
        chip.setColor(danger ? t[Ui.C_ERROR] : t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(r, Ui.buttonRadius(act, r.height()), Ui.buttonRadius(act, r.height()), chip);
        action.setTypeface(Ui.LABEL_FACE);
        action.setTextSize(Ui.sp(act, 9.5f));
        action.setColor(danger ? t[Ui.C_ON_ERROR] : t[Ui.C_ON_SECONDARY_CONTAINER]);
        c.drawText(label, r.centerX() - action.measureText(label) / 2f,
                baseline(action, r.centerY()), action);
    }

    private String titleWithoutExt(String name) {
        int suffix = name.lastIndexOf('.');
        return suffix > 0 ? name.substring(0, suffix) : name;
    }

    private String chapterOf(String name, int pctValue) {
        String chapter = Prefs.lastChapterTitle(act, name);
        if (chapter == null || chapter.trim().isEmpty()) {
            chapter = pctValue > 0 ? "第 " + (Prefs.chapter(act, name) + 1) + " 章" : "尚未开始阅读";
        }
        return chapter;
    }

    private void actionRects(int index, RectF pin, RectF del) {
        float d = Ui.unit(act);
        float w = getWidth();
        float rowTop = listTop - scroll + index * rowH;
        float middle = w / 2f;
        action.setTextSize(Ui.sp(act, 9.5f));
        action.setTypeface(Ui.LABEL_FACE);
        float minH = 34 * d;
        float y1 = rowTop + rowH - 4 * d;
        float y0 = Math.max(rowTop + 48 * d, y1 - minH);
        float baseline = baseline(action, (y0 + y1) / 2f);
        Paint.FontMetrics metrics = action.getFontMetrics();
        float textTop = baseline + metrics.top;
        float textBottom = baseline + metrics.bottom;
        float left = bandInset(textTop, textBottom, d);
        float available = middle - 2 * d - left;
        if (available < action.measureText("确认删除")) {
            pin.setEmpty();
            del.setEmpty();
            return;
        }
        pin.set(left, y0, middle - 2 * d, y1);
        del.set(middle + 2 * d, y0, w - left, y1);
    }

    private void drawEmpty(Canvas c, int[] t, float d, float pad) {
        float cx = getWidth() / 2f;
        float step = Math.min(d, (listBottom - listTop) / 116f);
        small.setColor(t[1]);
        small.setTextSize(Ui.sp(act, 17));
        boolean filtered = !searchQuery.isEmpty();
        String a = filtered ? "没有匹配的书籍" : "书架还是空的";
        c.drawText(a, cx - small.measureText(a) / 2f, listTop + 34 * step, small);
        small.setTextSize(Ui.sp(act, 10.5f));
        small.setColor(t[2]);
        String b = filtered ? "点下方清除搜索" : "扫码传书，或从文件夹导入 .txt / .epub";
        String shown = ellipsis(b, getWidth() - 2 * pad, small);
        c.drawText(shown, cx - small.measureText(shown) / 2f, listTop + 54 * step, small);

        float bw = 112 * d;
        float bh = 34 * step;
        emptyRect.set(cx - bw / 2f, listTop + 72 * step, cx + bw / 2f, listTop + 72 * step + bh);
        importRect.setEmpty();
        chip.setColor(t[Ui.C_PRIMARY_CONTAINER]);
        c.drawRoundRect(emptyRect, Ui.buttonRadius(act, bh), Ui.buttonRadius(act, bh), chip);
        value.setTextSize(Ui.sp(act, 12));
        value.setColor(t[Ui.C_ON_PRIMARY_CONTAINER]);
        String btn = filtered ? "清除搜索" : "导入书籍";
        c.drawText(btn, emptyRect.centerX() - value.measureText(btn) / 2f,
                emptyRect.centerY() + value.getTextSize() * 0.35f, value);
        value.setTextSize(Ui.sp(act, 10));
        small.setTextSize(Ui.sp(act, 10.5f));
    }

    private void drawTabs(Canvas c, int[] t, float d, float pad) {
        tabRects.clear();
        float y = 49 * d;
        float h = 28 * d;
        float gap = 4 * d;
        tabLeft = contentInset(d);
        tabRight = getWidth() - tabLeft;
        float available = tabRight - tabLeft;
        small.setTextSize(Ui.sp(act, 10.5f));
        small.setTypeface(Ui.LABEL_FACE);
        float minCell = 0;
        for (int i = 0; i < TABS.length; i++) {
            minCell = Math.max(minCell, small.measureText(tabLabel(i)) + 8 * d);
        }
        float cell = Math.max(minCell,
                (available - (TABS.length - 1) * gap) / TABS.length);
        tabMax = Math.max(0, cell * TABS.length + gap * (TABS.length - 1) - available);
        tabScroll = Math.min(tabScroll, tabMax);
        float x = tabLeft - tabScroll;
        c.save();
        c.clipRect(tabLeft, y, tabRight, y + h);
        while (tabRects.size() < TABS.length) tabRects.add(new RectF());
        for (int i = 0; i < TABS.length; i++) {
            String n = tabLabel(i);
            RectF r = tabRects.get(i);
            r.set(x, y, x + cell, y + h);
            boolean selected = i == 0;
            if (Ui.isMiuix(act)) {
                small.setTypeface(selected ? Ui.LABEL_FACE : Ui.BODY_FACE);
                small.setColor(selected ? t[Ui.C_PRIMARY] : t[Ui.C_ON_SURFACE_VARIANT]);
                c.drawText(n, r.centerX() - small.measureText(n) / 2f,
                        baseline(small, r.centerY() - 2 * d), small);
                if (selected) {
                    chip.setColor(t[Ui.C_PRIMARY]);
                    c.drawRoundRect(r.left + 12 * d, r.bottom - 3 * d,
                            r.right - 12 * d, r.bottom - d, d, d, chip);
                }
            } else {
                chip.setColor(selected ? t[Ui.C_PRIMARY_CONTAINER] : t[Ui.C_SURFACE_HIGH]);
                c.drawRoundRect(r, Ui.tabRadius(act, h), Ui.tabRadius(act, h), chip);
                small.setTypeface(selected ? Ui.LABEL_FACE : Ui.BODY_FACE);
                small.setColor(selected ? t[Ui.C_ON_PRIMARY_CONTAINER] : t[Ui.C_ON_SURFACE]);
                c.drawText(n, r.centerX() - small.measureText(n) / 2f, baseline(small, r.centerY()), small);
            }
            x += cell + gap;
        }
        c.restore();
    }

    private String ellipsis(String s, float width, TextPaint p) {
        return Ui.ellipsis(p, s, width);
    }

    private int indexAt(float y) {
        if (y < listTop || y > listBottom) return -1;
        int i = (int) ((y - listTop + scroll) / rowH);
        return (i >= 0 && i < books.size()) ? i : -1;
    }

    @Override
    protected boolean swipeBackEnabled() { return movingBook == null; }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float d = Ui.unit(act);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                finishBookDrag();
                if (longPress != null) handler.removeCallbacks(longPress);
                downX = e.getX();
                downY = e.getY();
                dragged = false;
                horizontal = false;
                downInTabs = downY < listTop;
                downIndex = downInTabs ? -1 : indexAt(downY);
                if (downIndex >= 0) {
                    longPress = new Runnable() {
                        @Override
                        public void run() {
                            dragged = true;
                            if (downIndex >= 0 && downIndex < books.size()) {
                                deleteArmed = null;
                                handler.removeCallbacks(clearDelete);
                                if (!searchQuery.isEmpty()) {
                                    Toast.makeText(act, "请先清除搜索，再长按拖动排序", Toast.LENGTH_SHORT).show();
                                    invalidate();
                                } else {
                                    movingBook = books.get(downIndex);
                                    movingPinned = Prefs.pinned(act, movingBook.getName());
                                    movingY = downY;
                                    updateDragScroll();
                                    invalidate();
                                }
                            }
                        }
                    };
                    handler.postDelayed(longPress, Ui.LIBRARY_LONG_PRESS_MS);
                }
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (downInTabs) {
                    if (Math.abs(dx) > 6 * d) {
                        handler.removeCallbacks(longPress);
                        dragged = true;
                        // Bound the offset before drawTabs computes both pixels and hit rectangles.
                        tabScroll = Math.max(0, Math.min(tabMax, tabScroll - dx));
                        downX = e.getX();
                        invalidate();
                    }
                    return true;
                }
                if (movingBook != null) {
                    movingY = e.getY();
                    moveBookAt(movingY);
                    updateDragScroll();
                    invalidate();
                    return true;
                }
                if (!horizontal && Math.abs(dx) > 24 * d && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    horizontal = true;
                    handler.removeCallbacks(longPress);
                }
                if (horizontal) return true;
                if (Math.abs(dy) > 8 * d) {
                    dragged = true;
                    handler.removeCallbacks(longPress);
                }
                if (dragged) {
                    scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - dy * Prefs.touchGain(act)));
                    saveScrollAnchor();
                    downY = e.getY();
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(longPress);
                if (movingBook != null) {
                    finishBookDrag();
                    downIndex = -1;
                    return true;
                }
                if (downInTabs) {
                    if (dragged || e.getX() < tabLeft || e.getX() > tabRight) return true;
                    for (int i = 0; i < tabRects.size(); i++) {
                        if (tabRects.get(i).contains(e.getX(), e.getY())) {
                            handleTab(i);
                            break;
                        }
                    }
                    return true;
                }
                if (horizontal) return true;
                if (dragged) return true;
                if (books.isEmpty() && emptyRect.contains(e.getX(), e.getY())) {
                    if (!searchQuery.isEmpty()) applySearch("");
                    else act.setScreen(new TransferHubView(act));
                    return true;
                }
                int i = indexAt(e.getY());
                if (i >= 0) {
                    actionRects(i, pinRect, deleteRect);
                    if (pinRect.contains(e.getX(), e.getY())) {
                        File f = books.get(i);
                        Prefs.setPinned(act, f.getName(), !Prefs.pinned(act, f.getName()));
                        deleteArmed = null;
                        reload();
                        invalidate();
                        return true;
                    }
                    if (deleteRect.contains(e.getX(), e.getY())) {
                        askDelete(books.get(i));
                        return true;
                    }
                    open(books.get(i));
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                cancelShelfPress();
                handler.removeCallbacks(clearDelete);
                return true;
        }
        return true;
    }

    private String tabLabel(int i) {
        if (i == 1) return "搜索";
        return act.getString(TABS[i]);
    }

    private void handleTab(int i) {
        if (i == 1) {
            showSearchDialog();
        } else if (i == 2) {
            act.setScreen(new AllBookmarksView(act));
        } else if (i == 3) {
            act.setScreen(new ReadingStatsView(act));
        } else if (i == 4) {
            act.setScreen(new SettingsView(act, new Runnable() {
                @Override
                public void run() {
                    act.showLibrary();
                }
            }));
        } else if (i == 5) {
            act.setScreen(new TransferHubView(act));
        } else {
            applySearch("");
        }
    }

    private void resetListPosition() {
        cancelShelfPress();
        handler.removeCallbacks(clearDelete);
        scroll = 0;
        act.libraryScroll = 0;
        act.libraryAnchor = null;
        act.libraryAnchorFraction = 0f;
    }

    private void applySearch(String query) {
        searchQuery = query.trim();
        shelfPreferences().edit().putString(SEARCH_KEY, searchQuery).apply();
        resetListPosition();
        reload();
        invalidate();
    }

    private void showSearchDialog() {
        cancelShelfPress();
        shelfDialog = LibrarySearchDialog.show(act, all, searchQuery, new LibrarySearchDialog.Callback() {
            @Override
            public void onApply(String query) {
                applySearch(query);
            }

            @Override
            public void onOpenBook(File book) {
                open(book);
            }
        });
    }

    private void dismissShelfDialog() {
        if (shelfDialog != null) {
            shelfDialog.dismiss();
            shelfDialog = null;
        }
    }

    private void askDelete(File f) {
        String name = f.getName();
        if (name.equals(deleteArmed)) {
            if (f.delete()) {
                Haptics.success(act);
                Bookmarks.clear(act, name);
                if (name.equals(Prefs.lastBook(act))) {
                    Prefs.clearLastBook(act);
                    Prefs.setReadingActive(act, false);
                }
            }
            deleteArmed = null;
            handler.removeCallbacks(clearDelete);
            reload();
            invalidate();
        } else {
            deleteArmed = name;
            Haptics.warning(act);
            handler.removeCallbacks(clearDelete);
            handler.postDelayed(clearDelete, Ui.CONFIRM_TIMEOUT_MS);
            invalidate();
        }
    }

    private int maxScroll() {
        if (books.isEmpty()) return 0;
        float end = listTop + books.size() * rowH;
        float centerLast = end - rowH / 2f - getHeight() / 2f;
        return Math.max(0, Math.round(Math.max(centerLast, end - listBottom)));
    }

    private void clampScroll() {
        if (getHeight() <= 0 || listBottom <= listTop) return;
        scroll = Math.max(0, Math.min(maxScroll(), scroll));
        saveScrollAnchor();
    }

    private void saveScrollAnchor() {
        act.libraryScroll = scroll;
        if (scroll == 0 || books.isEmpty()) {
            act.libraryAnchor = null;
            act.libraryAnchorFraction = 0f;
            return;
        }
        float position = scroll / rowH;
        int index = Math.max(0, Math.min(books.size() - 1, (int) position));
        act.libraryAnchor = books.get(index);
        act.libraryAnchorFraction = position - index;
    }

    private void open(File f) {
        act.openBook(f);
    }

    private void persistCustomOrder() {
        JSONArray saved = new JSONArray();
        for (String name : customOrder) saved.put(name);
        shelfPreferences().edit().putString(ORDER_KEY, saved.toString()).apply();
    }

    private void moveBookAt(float y) {
        if (movingBook == null || books.isEmpty()) return;
        int from = books.indexOf(movingBook);
        if (from < 0) return;
        int first = from, last = from;
        while (first > 0 && Prefs.pinned(act, books.get(first - 1).getName()) == movingPinned) first--;
        while (last + 1 < books.size() && Prefs.pinned(act, books.get(last + 1).getName()) == movingPinned) last++;
        float boundedY = Math.max(listTop, Math.min(listBottom - 1, y));
        int target = (int) ((boundedY - listTop + scroll) / rowH);
        target = Math.max(first, Math.min(last, target));
        if (target == from) return;
        books.remove(from);
        books.add(target, movingBook);
        all.clear();
        all.addAll(books); // Dragging is enabled only for the complete, unfiltered shelf.
        saveScrollAnchor();
    }

    private int dragScrollDelta() {
        if (movingBook == null || listBottom <= listTop) return 0;
        float edge = Math.min(32 * Ui.unit(act), (listBottom - listTop) / 3f);
        int step = Math.max(1, Math.round(7 * Ui.unit(act)));
        if (movingY < listTop + edge) return -step;
        if (movingY > listBottom - edge) return step;
        return 0;
    }

    private void updateDragScroll() {
        handler.removeCallbacks(autoScroll);
        if (dragScrollDelta() != 0) handler.postDelayed(autoScroll, 32);
    }

    private void finishBookDrag() {
        handler.removeCallbacks(autoScroll);
        if (movingBook == null) return;
        // Commit the visible order on release, cancel and lifecycle exit alike.
        customOrder.clear();
        for (File f : all) customOrder.add(f.getName());
        persistCustomOrder();
        movingBook = null;
        dragged = true;
        saveScrollAnchor();
        invalidate();
    }

    private void cancelShelfPress() {
        finishBookDrag();
        if (longPress != null) handler.removeCallbacks(longPress);
        longPress = null;
        downIndex = -1;
        downInTabs = false;
        dragged = true;
        deleteArmed = null;
        invalidate();
    }

    @Override
    public void onPause() {
        dismissShelfDialog();
        cancelShelfPress();
        handler.removeCallbacks(clearDelete);
        super.onPause();
    }

    @Override
    protected void onDetachedFromWindow() {
        dismissShelfDialog();
        cancelShelfPress();
        handler.removeCallbacks(clearDelete);
        super.onDetachedFromWindow();
    }

    @Override
    public boolean handleRotary(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_SCROLL) return false;
        float v = e.getAxisValue(MotionEvent.AXIS_SCROLL);
        if (v == 0f) v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (v == 0f || !Float.isFinite(v)) return false;
        float step = Ui.dp(act, Prefs.crownScrollDp(act, v));
        scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - step));
        saveScrollAnchor();
        invalidate();
        return true;
    }

    @Override
    public boolean handleKey(int code) {
        switch (code) {
            case android.view.KeyEvent.KEYCODE_NAVIGATE_NEXT:
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                scroll = Math.min(maxScroll(), scroll + (int) rowH);
                saveScrollAnchor();
                invalidate();
                return true;
            case android.view.KeyEvent.KEYCODE_NAVIGATE_PREVIOUS:
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
                scroll = Math.max(0, scroll - (int) rowH);
                saveScrollAnchor();
                invalidate();
                return true;
        }
        return false;
    }
}
