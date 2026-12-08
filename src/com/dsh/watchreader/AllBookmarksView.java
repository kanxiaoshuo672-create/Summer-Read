package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 书架顶栏「全部 · 书签」的全局书签页：
 * 先按书籍分组，点击书籍查看书签；点击跳转，长按两次删除。
 */
public class AllBookmarksView extends Screen {

    private static class Entry {
        final File file;
        final Bookmark bookmark;

        Entry(File file, Bookmark bookmark) {
            this.file = file;
            this.bookmark = bookmark;
        }
    }

    private static class BookGroup {
        final File file;
        final List<Entry> entries = new ArrayList<Entry>();

        BookGroup(File file) {
            this.file = file;
        }
    }

    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint bookLabel = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint chapterTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint snippet = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint button = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler();

    private final List<Entry> entries = new ArrayList<Entry>();
    private final List<BookGroup> groups = new ArrayList<BookGroup>();
    private String selectedBook;
    private int bookmarkCount;
    private int groupScroll;
    private boolean backPressed;

    private float listTop, listBottom, rowH, gap;
    private int scroll;
    private float downY;
    private int downIndex = -1;
    private boolean dragged, longFired;
    private int armedIndex = -1;
    private Runnable longPress;

    private final Runnable clearArmed = new Runnable() {
        @Override
        public void run() {
            armedIndex = -1;
            invalidate();
        }
    };

    public AllBookmarksView(MainActivity a) {
        super(a);
        title.setTextSize(Ui.headlineSize(a));
        title.setTypeface(Ui.TITLE_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        bookLabel.setTextSize(Ui.sp(a, 9.5f));
        bookLabel.setTypeface(Ui.LABEL_FACE);
        chapterTitle.setTextSize(Ui.sp(a, 13));
        chapterTitle.setTypeface(Ui.LABEL_FACE);
        snippet.setTextSize(Ui.sp(a, 10));
        snippet.setTypeface(Ui.BODY_FACE);
        button.setTextSize(Ui.sp(a, 10));
        button.setTypeface(Ui.LABEL_FACE);
        load();
    }

    private void load() {
        entries.clear();
        groups.clear();
        File[] fs = MainActivity.booksDir(act).listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f == null || !f.isFile()) continue;
                String n = f.getName().toLowerCase();
                if (!n.endsWith(".txt") && !n.endsWith(".epub")) continue;
                List<Bookmark> list = Bookmarks.list(act, f.getName());
                if (list.isEmpty()) continue;
                for (Bookmark b : list) entries.add(new Entry(f, b));
            }
        }
        Collections.sort(entries, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                long ta = Prefs.lastRead(act, a.file.getName());
                long tb = Prefs.lastRead(act, b.file.getName());
                if (ta != tb) return ta > tb ? -1 : 1;
                int c = a.file.getName().compareTo(b.file.getName());
                if (c != 0) return c;
                if (a.bookmark.chapter != b.bookmark.chapter) {
                    return a.bookmark.chapter - b.bookmark.chapter;
                }
                return a.bookmark.offset - b.bookmark.offset;
            }
        });
        bookmarkCount = entries.size();
        BookGroup group = null;
        for (Entry entry : entries) {
            if (group == null || !group.file.equals(entry.file)) {
                group = new BookGroup(entry.file);
                groups.add(group);
            }
            group.entries.add(entry);
        }
        entries.clear();
        if (selectedBook != null) {
            for (BookGroup item : groups) {
                if (selectedBook.equals(item.file.getName())) {
                    entries.addAll(item.entries);
                    break;
                }
            }
            if (entries.isEmpty()) {
                selectedBook = null;
                scroll = groupScroll;
            }
        }
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Ui.unit(act);
        listTop = 56 * d;
        listBottom = h - 10 * d;
        rowH = 66 * d;
        gap = 6 * d;
    }

    private int maxScroll() {
        float content = (selectedBook == null ? groups.size() : entries.size()) * (rowH + gap);
        return (int) Math.max(0, content - (listBottom - listTop));
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Ui.unit(act);
        float w = getWidth();
        title.setColor(t[Ui.C_ON_SURFACE]);
        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String h = selectedBook == null ? "书签" : "本书书签";
        boolean mi = Ui.isMiuix(act);
        float pad = 24 * d;
        if (selectedBook != null) {
            button.setColor(t[Ui.C_PRIMARY]);
            c.drawText("‹ 返回", pad, 26 * d, button);
            title.setTextSize(Ui.sp(act, 12));
        } else {
            title.setTextSize(Ui.headlineSize(act));
        }
        float titleX = mi ? pad : (w - title.measureText(h)) / 2f;
        if (selectedBook != null) titleX = w - pad - title.measureText(h);
        c.drawText(h, titleX, 26 * d, title);
        String count = selectedBook == null
                ? bookmarkCount + " 条 · " + groups.size() + " 本"
                : Ui.ellipsis(small, selectedBook, w - 2 * pad);
        float countX = mi ? pad : (w - small.measureText(count)) / 2f;
        c.drawText(count, countX, 44 * d, small);

        c.save();
        c.clipRect(0, listTop, w, listBottom);
        if (selectedBook == null && groups.isEmpty() || selectedBook != null && entries.isEmpty()) {
            String e1 = "还没有书签";
            String e2 = "阅读菜单 → 书签 → 添加当前位置";
            c.drawText(e1, (w - small.measureText(e1)) / 2f, listTop + 44 * d, small);
            small.setTextSize(Ui.sp(act, 9.5f));
            c.drawText(e2, (w - small.measureText(e2)) / 2f, listTop + 62 * d, small);
            small.setTextSize(Ui.sp(act, 10.5f));
        } else if (selectedBook == null) {
            for (int i = 0; i < groups.size(); i++) {
                float y = listTop - scroll + i * (rowH + gap);
                if (y + rowH < listTop || y > listBottom) continue;
                drawGroup(c, t, d, groups.get(i), y);
            }
        } else {
            for (int i = 0; i < entries.size(); i++) {
                float y = listTop - scroll + i * (rowH + gap);
                if (y + rowH < listTop || y > listBottom) continue;
                drawRow(c, t, d, entries.get(i), i, y);
            }
        }
        c.restore();
        Ui.drawScrollBlur(c, 0, listTop, getWidth(), listBottom, t[0],
                scroll, maxScroll(), Ui.scrollBlurEdge(act));
    }

    private void drawGroup(Canvas c, int[] t, float d, BookGroup group, float y) {
        card.setColor(Ui.cardColor(act, t));
        c.drawRoundRect(24 * d, y, getWidth() - 24 * d, y + rowH,
                Ui.cardRadius(act), Ui.cardRadius(act), card);
        String name = group.file.getName();
        bookLabel.setColor(t[Ui.C_ON_SURFACE]);
        c.drawText(Ui.ellipsis(bookLabel, name, getWidth() - 80 * d),
                38 * d, y + 28 * d, bookLabel);
        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String count = group.entries.size() + " 个书签  ›";
        float countW = small.measureText(count);
        c.drawText(count, getWidth() - 38 * d - countW, y + 48 * d, small);
    }

    private void drawRow(Canvas c, int[] t, float d, Entry e, int index, float y) {
        Bookmark b = e.bookmark;
        card.setColor(Ui.cardColor(act, t));
        c.drawRoundRect(24 * d, y, getWidth() - 24 * d, y + rowH,
                Ui.cardRadius(act), Ui.cardRadius(act), card);
        c.save();
        c.clipRect(24 * d, y, getWidth() - 24 * d, y + rowH);

        boolean armed = index == armedIndex;
        small.setTextSize(Ui.sp(act, 10));
        small.setTypeface(Ui.LABEL_FACE);
        String right = armed ? "再长按删除" : b.percent + "%";
        small.setColor(armed ? t[Ui.C_ERROR] : t[Ui.C_PRIMARY]);
        float rightW = small.measureText(right);
        float rightX = getWidth() - 36 * d - rightW;
        c.drawText(right, rightX, y + 16 * d, small);

        bookLabel.setColor(t[Ui.C_PRIMARY]);
        float bookMax = rightX - (24 * d + 14 * d) - 8 * d;
        c.drawText(Ui.ellipsis(bookLabel, e.file.getName(), bookMax),
                24 * d + 14 * d, y + 16 * d, bookLabel);

        String cht = b.title;
        if (cht == null || cht.trim().isEmpty()) cht = "第 " + (b.chapter + 1) + " 章";
        chapterTitle.setColor(t[Ui.C_ON_SURFACE]);
        c.drawText(Ui.ellipsis(chapterTitle, cht, getWidth() - 2 * (24 * d + 14 * d)),
                24 * d + 14 * d, y + 36 * d, chapterTitle);

        snippet.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        c.drawText(Ui.ellipsis(snippet, b.snippet, getWidth() - 2 * (24 * d + 14 * d)),
                24 * d + 14 * d, y + 55 * d, snippet);
        small.setTypeface(Ui.BODY_FACE);
        small.setTextSize(Ui.sp(act, 10.5f));
        c.restore();
    }

    private int indexAt(float y) {
        int size = selectedBook == null ? groups.size() : entries.size();
        if (y < listTop || y > listBottom || size == 0) return -1;
        int i = (int) ((y - listTop + scroll) / (rowH + gap));
        if (i < 0 || i >= size) return -1;
        float top = listTop - scroll + i * (rowH + gap);
        return y >= top && y <= top + rowH ? i : -1;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float d = Ui.unit(act);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                dragged = false;
                longFired = false;
                longPress = null;
                backPressed = selectedBook != null && e.getY() < listTop
                        && e.getX() < 72 * d;
                downIndex = backPressed ? -1 : indexAt(e.getY());
                if (selectedBook != null && downIndex >= 0) {
                    longPress = new Runnable() {
                        @Override
                        public void run() {
                            if (downIndex < 0 || downIndex >= entries.size()) return;
                            longFired = true;
                            if (armedIndex == downIndex) {
                                delete(downIndex);
                            } else {
                                armedIndex = downIndex;
                                Haptics.warning(act);
                                handler.removeCallbacks(clearArmed);
                                handler.postDelayed(clearArmed, Ui.CONFIRM_TIMEOUT_MS);
                                invalidate();
                            }
                        }
                    };
                    handler.postDelayed(longPress, Ui.BOOKMARK_LONG_PRESS_MS);
                }
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = e.getY() - downY;
                if (Math.abs(dy) > 8 * d) {
                    dragged = true;
                    if (longPress != null) handler.removeCallbacks(longPress);
                }
                if (dragged) {
                    scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - dy * Prefs.touchGain(act)));
                    downY = e.getY();
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (longPress != null) handler.removeCallbacks(longPress);
                if (dragged || longFired) return true;
                if (backPressed && e.getY() < listTop && e.getX() < 72 * d) {
                    onBack();
                    return true;
                }
                int i = indexAt(e.getY());
                if (i >= 0 && i == downIndex) {
                    if (selectedBook == null) openGroup(i);
                    else open(i);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (longPress != null) handler.removeCallbacks(longPress);
                return true;
        }
        return true;
    }

    private void openGroup(int index) {
        if (index < 0 || index >= groups.size()) return;
        groupScroll = scroll;
        selectedBook = groups.get(index).file.getName();
        entries.clear();
        entries.addAll(groups.get(index).entries);
        scroll = 0;
        armedIndex = -1;
        handler.removeCallbacks(clearArmed);
        invalidate();
    }

    private void open(int index) {
        if (index < 0 || index >= entries.size()) return;
        Entry e = entries.get(index);
        if (!e.file.isFile()) {
            Toast.makeText(act, "书籍已不在书架", Toast.LENGTH_SHORT).show();
            load();
            invalidate();
            return;
        }
        act.openBookAt(e.file, e.bookmark.chapter, e.bookmark.offset);
    }

    private void delete(int index) {
        if (index < 0 || index >= entries.size()) return;
        Entry e = entries.get(index);
        Bookmarks.remove(act, e.file.getName(), e.bookmark.chapter, e.bookmark.offset);
        Haptics.warning(act);
        armedIndex = -1;
        handler.removeCallbacks(clearArmed);
        load();
        invalidate();
        Toast.makeText(act, "已删除书签", Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean handleRotary(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_SCROLL) return false;
        float v = e.getAxisValue(MotionEvent.AXIS_SCROLL);
        if (v == 0f) v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (v == 0f || !Float.isFinite(v)) return false;
        float step = Ui.dp(act, Prefs.crownScrollDp(act, v));
        scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - step));
        invalidate();
        return true;
    }

    @Override
    public boolean onBack() {
        if (longPress != null) handler.removeCallbacks(longPress);
        handler.removeCallbacks(clearArmed);
        armedIndex = -1;
        if (selectedBook != null) {
            selectedBook = null;
            entries.clear();
            scroll = Math.max(0, Math.min(groupScroll, maxScroll()));
            invalidate();
        } else {
            act.showLibrary();
        }
        return true;
    }
}
