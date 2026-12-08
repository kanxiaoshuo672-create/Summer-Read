package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.MotionEvent;

/** 目录：滚动列表，点章节跳转。 */
public class TocView extends Screen {

    public interface Callback {
        void onPick(int chapter);
    }

    private final Book book;
    private final int current;
    private final Callback cb;
    private final Screen back;
    private final TextPaint item = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint head = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float rowH, listTop, listBottom;
    private int scroll;
    private float downY;
    private boolean dragged;

    public TocView(MainActivity a, Book b, int currentChapter, Callback c, Screen backScreen) {
        super(a);
        book = b;
        current = currentChapter;
        cb = c;
        back = backScreen;
        float d = Ui.unit(a);
        rowH = 48 * d;
        listTop = 74 * d;
        head.setTextSize(Ui.headlineSize(a));
        head.setTypeface(Ui.TITLE_FACE);
        item.setTextSize(Ui.sp(a, Ui.T_BODY));
        item.setTypeface(Ui.LABEL_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        scroll = (int) Math.max(0, (current - 2) * rowH);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        listBottom = h - Ui.dp(act, 30);
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        head.setColor(t[1]);
        item.setColor(t[1]);
        small.setColor(t[2]);
        float d = Ui.unit(act);
        float pad = 26 * d;
        String hh = "目录";
        boolean mi = Ui.isMiuix(act);
        float titleX = mi ? pad - 8 * d : (getWidth() - head.measureText(hh)) / 2f;
        c.drawText(hh, titleX, 38 * d, head);

        String cnt = book.chapterCount() + " 章";
        small.setTextSize(Ui.sp(act, 10));
        float cw = small.measureText(cnt) + 16 * d;
        float ch = 16 * d;
        float cx = mi ? pad - 8 * d : (getWidth() - cw) / 2f;
        chip.setColor(t[Ui.C_PRIMARY_CONTAINER]);
        c.drawRoundRect(cx, 50 * d, cx + cw, 50 * d + ch, Ui.buttonRadius(act, ch), Ui.buttonRadius(act, ch), chip);
        small.setColor(t[Ui.C_ON_PRIMARY_CONTAINER]);
        c.drawText(cnt, cx + 8 * d, 50 * d + ch * 0.7f, small);

        c.save();
        c.clipRect(0, listTop, getWidth(), listBottom);
        float y = listTop - scroll;
        for (int i = 0; i < book.chapterCount(); i++) {
            if (y + rowH >= listTop - rowH && y <= listBottom + rowH) {
                boolean sel = i == current;
                card.setColor(sel ? t[Ui.C_PRIMARY_CONTAINER] : Ui.cardHighColor(act, t));
                c.drawRoundRect(pad - 8 * d, y + 2 * d, getWidth() - pad + 8 * d,
                        y + rowH - 6 * d, Ui.cardRadius(act), Ui.cardRadius(act), card);
                c.save();
                c.clipRect(pad - 8 * d, y + 2 * d, getWidth() - pad + 8 * d, y + rowH - 6 * d);
                item.setColor(sel ? t[Ui.C_ON_PRIMARY_CONTAINER] : t[1]);
                String s = book.chapterTitle(i);
                c.drawText(ellipsis(s, getWidth() - 2 * pad - 16 * d, item), pad + 4 * d, y + 27 * d, item);
                c.restore();
            }
            y += rowH;
        }
        c.restore();
        Ui.drawScrollBlur(c, 0, listTop, getWidth(), listBottom, t[0],
                scroll, maxScroll(), Ui.scrollBlurEdge(act));
    }

    private String ellipsis(String s, float width, TextPaint p) {
        return Ui.ellipsis(p, s, width);
    }

    private int maxScroll() {
        return Math.max(0, (int) (book.chapterCount() * rowH - (listBottom - listTop)));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getAction()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                dragged = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dy = e.getY() - downY;
                if (Math.abs(dy) > Ui.dp(act, 8)) dragged = true;
                if (dragged) {
                    scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - dy * Prefs.touchGain(act)));
                    downY = e.getY();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragged && e.getY() > listTop && e.getY() < listBottom) {
                    int i = (int) ((e.getY() - listTop + scroll) / rowH);
                    if (i >= 0 && i < book.chapterCount()) {
                        cb.onPick(i);
                        return true;
                    }
                }
                return true;
        }
        return true;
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
    public boolean handleKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_NAVIGATE_NEXT:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                scroll = Math.min(maxScroll(), scroll + (int) rowH);
                invalidate();
                return true;
            case KeyEvent.KEYCODE_NAVIGATE_PREVIOUS:
            case KeyEvent.KEYCODE_DPAD_UP:
                scroll = Math.max(0, scroll - (int) rowH);
                invalidate();
                return true;
        }
        return false;
    }

    @Override
    public boolean onBack() {
        act.setScreen(back);
        return true;
    }
}
