package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** 书签列表：添加当前位置、跳转、长按两次删除。 */
public class BookmarkView extends Screen {

    private final ReaderView reader;
    private final Book book;
    private final Runnable onBack;
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint rowTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint rowSub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint button = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler();

    private final RectF addRect = new RectF();
    private final List<Bookmark> items = new ArrayList<Bookmark>();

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

    public BookmarkView(MainActivity a, ReaderView reader, Book book, Runnable back) {
        super(a);
        this.reader = reader;
        this.book = book;
        this.onBack = back;
        title.setTextSize(Ui.headlineSize(a));
        title.setTypeface(Ui.TITLE_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        rowTitle.setTextSize(Ui.sp(a, 13));
        rowTitle.setTypeface(Ui.LABEL_FACE);
        rowSub.setTextSize(Ui.sp(a, 10));
        rowSub.setTypeface(Ui.BODY_FACE);
        button.setTextSize(Ui.sp(a, 12));
        button.setTypeface(Ui.LABEL_FACE);
        reload();
    }

    private void reload() {
        items.clear();
        items.addAll(Bookmarks.list(act, book.file().getName()));
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Ui.unit(act);
        float pad = 24 * d;
        addRect.set(pad, 54 * d, w - pad, 86 * d);
        listTop = 94 * d;
        listBottom = h - 10 * d;
        rowH = 62 * d;
        gap = 6 * d;
    }

    private int maxScroll() {
        float content = items.size() * (rowH + gap);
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
        String head = "书签";
        boolean mi = Ui.isMiuix(act);
        float pad = 24 * d;
        float titleX = mi ? pad : (w - title.measureText(head)) / 2f;
        c.drawText(head, titleX, 26 * d, title);
        String count = items.size() + " 个书签";
        float countX = mi ? pad : (w - small.measureText(count)) / 2f;
        c.drawText(count, countX, 44 * d, small);

        boolean exists = reader.bookmarkExists();
        chip.setColor(exists ? t[Ui.C_SURFACE_HIGH] : t[Ui.C_PRIMARY]);
        c.drawRoundRect(addRect, Ui.buttonRadius(act, addRect.height()),
                Ui.buttonRadius(act, addRect.height()), chip);
        button.setColor(exists ? t[Ui.C_ON_SURFACE_VARIANT] : t[Ui.C_ON_PRIMARY]);
        String add = exists ? "已在此处" : "＋ 添加当前位置";
        c.drawText(add, (w - button.measureText(add)) / 2f,
                addRect.centerY() + button.getTextSize() * 0.35f, button);

        c.save();
        c.clipRect(0, listTop, w, listBottom);
        if (items.isEmpty()) {
            small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            String e1 = "还没有书签";
            String e2 = "阅读菜单 → 书签 → 添加当前位置";
            c.drawText(e1, (w - small.measureText(e1)) / 2f, listTop + 42 * d, small);
            small.setTextSize(Ui.sp(act, 9.5f));
            c.drawText(e2, (w - small.measureText(e2)) / 2f, listTop + 60 * d, small);
            small.setTextSize(Ui.sp(act, 10.5f));
        } else {
            for (int i = 0; i < items.size(); i++) {
                float y = listTop - scroll + i * (rowH + gap);
                if (y + rowH < listTop || y > listBottom) continue;
                drawRow(c, t, d, items.get(i), i, y);
            }
        }
        c.restore();
        Ui.drawScrollBlur(c, 0, listTop, getWidth(), listBottom, t[0],
                scroll, maxScroll(), Ui.scrollBlurEdge(act));
    }

    private void drawRow(Canvas c, int[] t, float d, Bookmark b, int index, float y) {
        card.setColor(Ui.cardColor(act, t));
        c.drawRoundRect(24 * d, y, getWidth() - 24 * d, y + rowH,
                Ui.cardRadius(act), Ui.cardRadius(act), card);
        c.save();
        c.clipRect(24 * d, y, getWidth() - 24 * d, y + rowH);
        String chapter = b.title;
        if (chapter == null || chapter.trim().isEmpty()) chapter = book.chapterTitle(b.chapter);
        if (chapter == null || chapter.trim().isEmpty()) chapter = "第 " + (b.chapter + 1) + " 章";
        rowTitle.setColor(t[Ui.C_ON_SURFACE]);
        rowSub.setColor(t[Ui.C_ON_SURFACE_VARIANT]);

        boolean armed = index == armedIndex;
        small.setTextSize(Ui.sp(act, 10));
        small.setTypeface(Ui.LABEL_FACE);
        String right = armed ? "再长按删除" : b.percent + "%";
        small.setColor(armed ? t[Ui.C_ERROR] : t[Ui.C_PRIMARY]);
        float rightW = small.measureText(right);
        float rightX = getWidth() - 36 * d - rightW;
        c.drawText(right, rightX, y + 23 * d, small);

        float titleW = rightX - (24 * d + 14 * d) - 8 * d;
        c.drawText(ellipsis(chapter, titleW, rowTitle), 24 * d + 14 * d, y + 23 * d, rowTitle);
        rowSub.setTextSize(Ui.sp(act, 10));
        c.drawText(ellipsis(b.snippet, getWidth() - 2 * (24 * d + 14 * d), rowSub),
                24 * d + 14 * d, y + 43 * d, rowSub);
        small.setTypeface(Ui.BODY_FACE);
        small.setTextSize(Ui.sp(act, 10.5f));
        c.restore();
    }

    private int indexAt(float y) {
        if (y < listTop || y > listBottom || items.isEmpty()) return -1;
        int i = (int) ((y - listTop + scroll) / (rowH + gap));
        if (i < 0 || i >= items.size()) return -1;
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
                downIndex = indexAt(e.getY());
                if (downIndex >= 0) {
                    longPress = new Runnable() {
                        @Override
                        public void run() {
                            if (downIndex < 0 || downIndex >= items.size()) return;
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
                if (addRect.contains(e.getX(), e.getY())) {
                    add();
                    return true;
                }
                int i = indexAt(e.getY());
                if (i >= 0) jump(i);
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (longPress != null) handler.removeCallbacks(longPress);
                return true;
        }
        return true;
    }

    private void add() {
        if (reader.bookmarkExists()) {
            Toast.makeText(act, "这里已经有书签了", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean ok = reader.addBookmarkHere();
        if (ok) Haptics.tick(act);
        reload();
        invalidate();
        Toast.makeText(act, ok ? "已添加书签" : "书签已满（最多 " + Bookmarks.MAX + " 个）", Toast.LENGTH_SHORT).show();
    }

    private void jump(int index) {
        Bookmark b = items.get(index);
        reader.openBookmark(b.chapter, b.offset);
        onBack.run();
    }

    private void delete(int index) {
        if (index < 0 || index >= items.size()) return;
        Bookmark b = items.get(index);
        Bookmarks.remove(act, book.file().getName(), b.chapter, b.offset);
        Haptics.warning(act);
        armedIndex = -1;
        handler.removeCallbacks(clearArmed);
        reload();
        invalidate();
        Toast.makeText(act, "已删除书签", Toast.LENGTH_SHORT).show();
    }

    private String ellipsis(String s, float width, TextPaint p) {
        if (s == null) return "";
        if (p.measureText(s) <= width) return s;
        String e = "…";
        int n = s.length();
        while (n > 1 && p.measureText(s.substring(0, n) + e) > width) n--;
        return s.substring(0, n) + e;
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
        onBack.run();
        return true;
    }
}
