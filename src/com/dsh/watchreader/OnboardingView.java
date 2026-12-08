package com.dsh.watchreader;

import android.graphics.Canvas;
import github.summer_moon.dsh.R;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/** Three-page guide. The content scrolls independently of the page actions. */
public class OnboardingView extends Screen {
    private static final int[] HEADINGS = {R.string.guide_welcome, R.string.guide_import, R.string.guide_read};
    private static final int[] INTRO = {R.string.guide_style, R.string.guide_shelf, R.string.guide_gestures};
    private final Runnable done;
    private final Paint shape = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint actionLabel = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint body = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF panel = new RectF(), next = new RectF(), skip = new RectF();
    private final RectF[] choices = {new RectF(), new RectF()};
    private final int slop;
    private final float d;
    private int page;
    private boolean mi, active, dragged, vertical, finished;
    private float downX, downY, downScroll, scroll, maxScroll, radius;
    private StaticLayout intro, note;
    private final StaticLayout[] names = new StaticLayout[2], descriptions = new StaticLayout[2];
    private float introY, noteY;

    public OnboardingView(MainActivity a, Runnable done) {
        super(a);
        this.done = done;
        d = Ui.unit(a);
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        title.setTypeface(Ui.TITLE_FACE);
        title.setTextSize(20 * d);
        actionLabel.setTypeface(Ui.LABEL_FACE);
        label.setTypeface(Ui.LABEL_FACE);
        label.setTextSize(12 * d);
        body.setTypeface(Ui.BODY_FACE);
        body.setTextSize(11 * d);
    }

    private String nextText() { return page == HEADINGS.length - 1 ? act.getString(R.string.start_reading) : act.getString(R.string.next_page); }

    private void fitLabel(TextPaint paint, String text, float preferred, float maxWidth, float maxHeight) {
        paint.setTextSize(preferred);
        float fit = Math.min(maxWidth / paint.measureText(text), maxHeight / (paint.descent() - paint.ascent()));
        if (fit < 1f) paint.setTextSize(preferred * fit);
    }

    private StaticLayout wrap(String text, TextPaint paint, float width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, Math.max(1, (int) width))
                .setAlignment(mi ? Layout.Alignment.ALIGN_NORMAL : Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false).build();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        layoutPage();
    }

    private void layoutPage() {
        if (getWidth() == 0 || getHeight() == 0) return;
        mi = Ui.isMiuix(act);
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        radius = Ui.roundScreenRadius(getWidth(), getHeight());
        // Each corner lies inside the circle: .84² + .49² < 1 and .60² + .76² < 1.
        panel.set(cx - .84f * radius, cy - .49f * radius, cx + .84f * radius, cy + .38f * radius);
        float outer = .60f * radius, top = cy + .44f * radius, bottom = cy + .76f * radius;
        skip.set(cx - outer, top, cx - outer * .26f, bottom);
        next.set(skip.right + .04f * radius, top, cx + outer, bottom);
        // The title band ends at ±.80 radii vertically, leaving a 1.20-radius chord.
        fitLabel(title, act.getString(HEADINGS[page]), 20 * d, 1.16f * radius, .28f * radius);
        fitLabel(actionLabel, nextText(), 12 * d, next.width() * .88f, next.height() * .84f);
        float inset = 6 * d, left = panel.left + inset, right = panel.right - inset;
        float width = right - left;
        intro = wrap(act.getString(INTRO[page]), label, width);
        introY = panel.top + inset;
        float y = introY + intro.getHeight() + 3 * d;
        String[] first, second;
        if (page == 0) {
            first = new String[]{"M3E", "MIUIX"};
            second = new String[]{"柔和 · 胶囊", "简洁 · 蓝色"};
        } else if (page == 1) {
            first = new String[]{"手机传书", "文件夹导入"};
            second = new String[]{"扫码上传 TXT / EPUB", "选择手表本地文件"};
        } else {
            first = new String[]{"轻点屏幕", "长按正文"};
            second = new String[]{"翻页", "目录 / 设置"};
        }
        boolean columns = !mi && width >= 124 * d;
        float itemWidth = columns ? (width - 4 * d) / 2 : width;
        float rowBottom = y;
        for (int i = 0; i < 2; i++) {
            float x = columns ? left + i * (itemWidth + 4 * d) : left;
            names[i] = wrap(first[i], label, itemWidth - 10 * d);
            descriptions[i] = wrap(second[i], body, itemWidth - 10 * d);
            float height = names[i].getHeight() + descriptions[i].getHeight() + 8 * d;
            choices[i].set(x, y, x + itemWidth, y + height);
            rowBottom = Math.max(rowBottom, y + height);
            if (!columns) y = rowBottom + 3 * d;
        }
        noteY = rowBottom + 4 * d;
        String hint = page == 0 ? "之后也可以在设置中更改" : page == 2 ? "滑动或转表冠滚动 · 设置调字体" : "";
        note = hint.isEmpty() ? null : wrap(hint, body, width);
        maxScroll = Math.max(0, noteY + (note == null ? 0 : note.getHeight()) + inset - panel.bottom);
        scroll = Math.min(scroll, maxScroll);
        invalidate();
    }

    private void textBlock(Canvas c, StaticLayout block, float x, float y) {
        c.save();
        c.translate(x, y);
        block.draw(c);
        c.restore();
    }

    private void centered(Canvas c, String text, TextPaint p, float cx, float cy) {
        c.drawText(text, cx - p.measureText(text) / 2f, cy - (p.ascent() + p.descent()) / 2f, p);
    }

    @Override protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[Ui.C_BG]);
        if (intro == null) return;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        title.setColor(t[Ui.C_ON_SURFACE]);
        centered(c, act.getString(HEADINGS[page]), title, cx, cy - .66f * radius);
        if (!mi) {
            shape.setColor(t[Ui.C_SURFACE]);
            c.drawRoundRect(panel, 12 * d, 12 * d, shape);
        }
        c.save();
        c.clipRect(panel);
        c.translate(0, -scroll);
        label.setColor(t[Ui.C_ON_SURFACE]);
        textBlock(c, intro, panel.left + 6 * d, introY);
        for (int i = 0; i < choices.length; i++) {
            RectF r = choices[i];
            boolean selected = page == 0 && i == Prefs.style(act);
            shape.setColor(t[mi ? Ui.C_SURFACE : selected ? Ui.C_PRIMARY_CONTAINER : Ui.C_SECONDARY_CONTAINER]);
            float corner = (mi ? 5 : 12) * d;
            c.drawRoundRect(r, corner, corner, shape);
            if (mi && selected) {
                shape.setColor(t[Ui.C_PRIMARY]);
                c.drawRoundRect(r.left, r.top + 5 * d, r.left + 2 * d, r.bottom - 5 * d, d, d, shape);
            }
            int foreground = mi ? t[Ui.C_ON_SURFACE] : t[selected ? Ui.C_ON_PRIMARY_CONTAINER : Ui.C_ON_SECONDARY_CONTAINER];
            label.setColor(mi && selected ? t[Ui.C_PRIMARY] : foreground);
            body.setColor(mi ? t[Ui.C_ON_SURFACE_VARIANT] : foreground);
            textBlock(c, names[i], r.left + 5 * d, r.top + 4 * d);
            textBlock(c, descriptions[i], r.left + 5 * d, r.top + 4 * d + names[i].getHeight());
        }
        body.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        if (note != null) textBlock(c, note, panel.left + 6 * d, noteY);
        c.restore();
        if (maxScroll > 0) {
            float thumb = panel.height() * panel.height() / (panel.height() + maxScroll);
            float y = panel.top + (panel.height() - thumb) * scroll / maxScroll;
            shape.setColor(t[Ui.C_OUTLINE]);
            c.drawRoundRect(panel.right - 2 * d, y, panel.right, y + thumb, d, d, shape);
        }
        shape.setColor(t[Ui.C_PRIMARY]);
        float corner = mi ? 7 * d : next.height() / 2;
        c.drawRoundRect(next, corner, corner, shape);
        actionLabel.setTextSize(Math.min(12 * d, next.height() * 0.48f));
        actionLabel.setColor(t[Ui.C_ON_PRIMARY]);
        centered(c, page == HEADINGS.length - 1 ? act.getString(R.string.start_reading) : act.getString(R.string.next_page), actionLabel, next.centerX(), next.centerY());
        actionLabel.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        centered(c, act.getString(R.string.skip), actionLabel, skip.centerX(), skip.centerY());
        float progressY = cy + .85f * radius;
        if (mi) centered(c, (page + 1) + " / 3", body, cx, progressY);
        else for (int i = 0; i < HEADINGS.length; i++) {
            shape.setColor(t[i == page ? Ui.C_PRIMARY : Ui.C_OUTLINE]);
            c.drawCircle(cx + (i - 1) * 8 * d, progressY, (i == page ? 3 : 2) * d, shape);
        }
    }

    private RectF target(float x, float y) {
        if (next.contains(x, y)) return next;
        if (skip.contains(x, y)) return skip;
        if (page == 0 && panel.contains(x, y)) {
            for (RectF r : choices) if (r.contains(x, y + scroll)) return r;
        }
        return null;
    }

    private void move(float x, float y) {
        float dx = x - downX, dy = y - downY;
        if (!dragged && Math.max(Math.abs(dx), Math.abs(dy)) > slop) {
            dragged = true;
            vertical = Math.abs(dy) >= Math.abs(dx);
        }
        if (dragged && vertical) setScroll(downScroll - dy);
    }

    private void setScroll(float value) {
        scroll = Math.max(0, Math.min(maxScroll, value));
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                downScroll = scroll;
                active = true;
                dragged = vertical = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (active) move(x, y);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                active = false;
                break;
            case MotionEvent.ACTION_UP:
                if (!active) break;
                active = false;
                move(x, y);
                if (dragged) {
                    float dx = x - downX;
                    if (!vertical && Math.abs(dx) > Math.max(2 * slop, .22f * radius)
                            && Math.abs(dx) > Math.abs(y - downY) * 1.4f) {
                        changePage(page + (dx < 0 ? 1 : -1));
                    }
                    break;
                }
                RectF hit = target(x, y);
                if (hit == null || hit != target(downX, downY)) break;
                if (hit == skip || (hit == next && page == HEADINGS.length - 1)) finish();
                else if (hit == next) changePage(page + 1);
                else {
                    Prefs.setStyle(act, hit == choices[0] ? Prefs.STYLE_M3E : Prefs.STYLE_MIUIX);
                    act.applyThemeBackground();
                    layoutPage();
                }
                break;
        }
        return true;
    }

    @Override public boolean handleRotary(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_SCROLL || maxScroll <= 0) return false;
        float delta = e.getAxisValue(MotionEvent.AXIS_SCROLL);
        if (delta == 0) delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (delta == 0 || !Float.isFinite(delta)) return false;
        float step = Ui.dp(act, Prefs.crownScrollDp(act, delta));
        setScroll(scroll - step);
        return true;
    }

    private void changePage(int index) {
        if (index < 0 || index >= HEADINGS.length) return;
        page = index;
        scroll = 0;
        layoutPage();
    }

    private void finish() {
        if (finished) return;
        finished = true;
        if (done != null) done.run();
    }

    @Override public boolean onBack() {
        if (page > 0) changePage(page - 1);
        else finish();
        return true;
    }
}
