package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.view.MotionEvent;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 阅读统计：一张总览卡（今日 / 本周 / 累计 + 本周七日柱状）加可滚动的书目列表。
 *
 * 每日时长只保留最近 30 天；累计与每本书的时长不受影响。
 * 页面整体滚动，底部用背景渐变收边，避免半行文字被圆屏生硬切断。
 */
public class ReadingStatsView extends Screen {

    private static class Row {
        File file;
        int seconds;
        int percent;
    }

    private static final float CARD_TOP = 2;
    private static final float CARD_H = 80;
    private static final float SECTION_BASELINE = 94;
    private static final float ROWS_TOP = 104;
    private static final float ROW_H = 44;
    private static final float BOTTOM_PAD = 26;

    private final TextPaint head = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint metricLabel = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint metricValue = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint dayLabel = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint section = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint item = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tiny = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chevron = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final List<Row> rows = new ArrayList<Row>();
    private final int[] weekSeconds = new int[7];

    private int todayIndex;
    private int todaySeconds;
    private int weekTotal;
    private int totalSeconds;
    private float cardPad, rowPad, viewportTop, viewportBottom;
    private int scroll;
    private float downY;
    private boolean dragged;

    public ReadingStatsView(MainActivity a) {
        super(a);
        float d = Ui.unit(a);
        cardPad = 36 * d;
        rowPad = 34 * d;
        head.setTextSize(Ui.sp(a, Ui.isMiuix(a) ? 19 : Ui.T_TITLE));
        head.setTypeface(Ui.TITLE_FACE);
        metricLabel.setTextSize(Ui.sp(a, 10));
        metricLabel.setTypeface(Ui.LABEL_FACE);
        metricValue.setTextSize(Ui.sp(a, 15));
        metricValue.setTypeface(Ui.TITLE_FACE);
        dayLabel.setTextSize(Ui.sp(a, 9));
        section.setTextSize(Ui.sp(a, Ui.T_LABEL));
        section.setTypeface(Ui.LABEL_FACE);
        item.setTextSize(Ui.sp(a, Ui.T_BODY));
        item.setTypeface(Ui.LABEL_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        tiny.setTextSize(Ui.sp(a, 9));
        tiny.setTypeface(Ui.BODY_FACE);
        line.setStrokeWidth(1 * d);
        chevron.setStyle(Paint.Style.STROKE);
        chevron.setStrokeWidth(1.5f * d);
        chevron.setStrokeCap(Paint.Cap.ROUND);
        load();
    }

    private void load() {
        rows.clear();
        File[] fs = MainActivity.booksDir(act).listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (!f.isFile()) continue;
                String n = f.getName().toLowerCase();
                if (!n.endsWith(".txt") && !n.endsWith(".epub")) continue;
                Row r = new Row();
                r.file = f;
                r.seconds = Prefs.bookSeconds(act, f.getName());
                r.percent = Prefs.percent(act, f.getName());
                rows.add(r);
            }
        }
        Collections.sort(rows, new Comparator<Row>() {
            @Override
            public int compare(Row a, Row b) {
                return b.seconds - a.seconds;
            }
        });

        int[] days = Prefs.weekSecondsByDay(act);
        weekTotal = 0;
        for (int i = 0; i < weekSeconds.length; i++) {
            weekSeconds[i] = days[i];
            weekTotal += days[i];
        }
        todayIndex = ReadingDays.todayIndex();
        todaySeconds = weekSeconds[todayIndex];
        totalSeconds = Prefs.totalSeconds(act);
        scroll = (int) Math.max(0f, Math.min(scroll, maxScroll()));
    }

    @Override
    public void onShown() {
        load();
        invalidate();
    }

    @Override
    public void onResume() {
        load();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Ui.unit(act);
        viewportTop = 30 * d;
        viewportBottom = h - 7 * d;
        scroll = (int) Math.max(0f, Math.min(scroll, maxScroll()));
    }

    private float maxScroll() {
        float visible = viewportBottom - viewportTop;
        if (visible <= 0) return 0;
        float d = Ui.unit(act);
        return Math.max(0, ROWS_TOP * d + rows.size() * ROW_H * d + BOTTOM_PAD * d - visible);
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Ui.unit(act);
        float w = getWidth();

        head.setColor(t[1]);
        String title = "阅读统计";
        boolean mi = Ui.isMiuix(act);
        float titleX = mi ? cardPad : (w - head.measureText(title)) / 2f;
        c.drawText(title, titleX, 22 * d, head);

        c.save();
        c.clipRect(0, viewportTop, w, viewportBottom);
        float base = viewportTop - scroll;
        drawDashboard(c, t, d, w, base);
        drawSection(c, t, d, w, base);
        if (rows.isEmpty()) {
            drawEmpty(c, t, d, w, base);
        } else {
            drawRows(c, t, d, w, base);
        }
        c.restore();

        // 顶部渐隐：内容滚到标题下方时柔和收边
        if (scroll > 0) {
            float fade = 16 * d;
            scrim.setShader(new LinearGradient(0, viewportTop, 0, viewportTop + fade,
                    t[0], t[0] & 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(0, viewportTop, w, viewportTop + fade, scrim);
        }

        // 底部渐隐 + 下滑箭头：只在还有内容时出现
        int max = (int) maxScroll();
        if (max > 10 * d && scroll < max - 1) {
            float fade = 20 * d;
            scrim.setShader(new LinearGradient(0, viewportBottom - fade, 0, viewportBottom,
                    t[0] & 0x00FFFFFF, t[0], Shader.TileMode.CLAMP));
            c.drawRect(0, viewportBottom - fade, w, viewportBottom, scrim);

            float cx = w / 2f;
            float cy = viewportBottom - 8 * d;
            chevron.setColor(t[2]);
            chevron.setAlpha(150);
            c.drawLine(cx - 4 * d, cy - 2 * d, cx, cy + 2 * d, chevron);
            c.drawLine(cx, cy + 2 * d, cx + 4 * d, cy - 2 * d, chevron);
        }
    }

    private void drawDashboard(Canvas c, int[] t, float d, float w, float base) {
        float top = base + CARD_TOP * d;
        float left = cardPad;
        float right = w - cardPad;
        float bottom = top + CARD_H * d;
        card.setShader(null);
        card.setColor(Ui.isMiuix(act) ? t[Ui.C_SURFACE] : t[Ui.C_SURFACE_HIGH]);
        c.drawRoundRect(left, top, right, bottom, Ui.cardRadius(act), Ui.cardRadius(act), card);
        c.save();
        c.clipRect(left, top, right, bottom);

        float innerL = left + 8 * d;
        float innerR = right - 8 * d;
        float cw = (innerR - innerL) / 3f;
        String[] labels = {"今日", "本周", "累计"};
        String[] values = {
                Prefs.durationShort(todaySeconds),
                Prefs.durationShort(weekTotal),
                Prefs.durationShort(totalSeconds)
        };
        for (int i = 0; i < 3; i++) {
            float cx = innerL + cw * (i + 0.5f);
            metricLabel.setColor(t[2]);
            c.drawText(labels[i], cx - metricLabel.measureText(labels[i]) / 2f,
                    top + 14 * d, metricLabel);

            float size = i == 0 ? 20 : 14.5f;
            metricValue.setTextSize(Ui.sp(act, size));
            while (size > 10 && metricValue.measureText(values[i]) > cw - 6 * d) {
                size -= 0.5f;
                metricValue.setTextSize(Ui.sp(act, size));
            }
            metricValue.setColor(i == 0 ? t[4] : t[1]);
            c.drawText(values[i], cx - metricValue.measureText(values[i]) / 2f,
                    top + 38 * d, metricValue);

            if (i < 2) {
                line.setColor(t[Ui.C_OUTLINE]);
                line.setAlpha(70);
                float x = innerL + cw * (i + 1);
                c.drawLine(x, top + 10 * d, x, top + 40 * d, line);
            }
        }

        // 本周七日柱：今日用强调色，其余用次级色的低透明度
        line.setColor(t[Ui.C_OUTLINE]);
        line.setAlpha(60);
        c.drawLine(innerL + 12 * d, top + 44 * d, innerR - 12 * d, top + 44 * d, line);

        float chartL = innerL + 14 * d;
        float chartR = innerR - 14 * d;
        float barBase = top + 63 * d;
        int max = 1;
        for (int v : weekSeconds) if (v > max) max = v;
        float slot = (chartR - chartL) / 7f;
        float barW = Math.min(11 * d, slot * 0.55f);
        float maxH = 16 * d;
        for (int i = 0; i < 7; i++) {
            float cx = chartL + slot * (i + 0.5f);
            int sec = weekSeconds[i];
            if (sec > 0) {
                float h = Math.max(2 * d, maxH * sec / (float) max);
                bar.setColor(i == todayIndex ? t[Ui.C_PRIMARY] : t[Ui.C_SECONDARY]);
                bar.setAlpha(i == todayIndex ? 255 : 95);
                rect.set(cx - barW / 2f, barBase - h, cx + barW / 2f, barBase);
                c.drawRoundRect(rect, 2 * d, 2 * d, bar);
            }
            boolean today = i == todayIndex;
            dayLabel.setColor(today ? t[Ui.C_PRIMARY] : t[Ui.C_ON_SURFACE_VARIANT]);
            dayLabel.setTypeface(today ? Ui.LABEL_FACE : Ui.BODY_FACE);
            String label = ReadingDays.weekLabel(i);
            c.drawText(label, cx - dayLabel.measureText(label) / 2f,
                    top + 77 * d, dayLabel);
        }
        c.restore();
    }

    private void drawSection(Canvas c, int[] t, float d, float w, float base) {
        float y = base + SECTION_BASELINE * d;
        section.setColor(Ui.sectionColor(act, t));
        c.drawText("按书籍", rowPad + 8 * d, y, section);
        int read = 0;
        for (Row r : rows) if (r.seconds > 0) read++;
        String info = "共 " + rows.size() + " 本 · 已读 " + read + " 本";
        tiny.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        float infoRight = w - rowPad - 8 * d;
        float infoMax = infoRight - (rowPad + 8 * d + section.measureText("按书籍") + 8 * d);
        String shown = Ui.ellipsis(tiny, info, Math.max(0, infoMax));
        c.drawText(shown, infoRight - tiny.measureText(shown), y, tiny);
    }

    private void drawEmpty(Canvas c, int[] t, float d, float w, float base) {
        small.setColor(t[2]);
        String s = "还没有阅读记录";
        c.drawText(s, (w - small.measureText(s)) / 2f, base + 150 * d, small);
        tiny.setColor(t[2]);
        String tip = "打开一本书开始计时";
        c.drawText(tip, (w - tiny.measureText(tip)) / 2f, base + 168 * d, tiny);
    }

    private void drawRows(Canvas c, int[] t, float d, float w, float base) {
        float rowH = ROW_H * d;
        float y = base + ROWS_TOP * d;
        for (Row row : rows) {
            // 行内两行文字都要落在视口内才画，避免圆屏底部出现半截书名
            if (y + rowH < viewportTop || y + 31 * d > viewportBottom - 2 * d) {
                y += rowH;
                continue;
            }
            card.setColor(Ui.cardHighColor(act, t));
            c.drawRoundRect(rowPad, y + 1 * d, w - rowPad, y + rowH - 2 * d,
                    Ui.cardRadius(act), Ui.cardRadius(act), card);
            c.save();
            c.clipRect(rowPad, y + 1 * d, w - rowPad, y + rowH - 2 * d);

            String pct = row.percent > 0 ? row.percent + "%" : "未读";
            small.setColor(t[Ui.C_ON_PRIMARY_CONTAINER]);
            float pctW = small.measureText(pct);
            float pillW = pctW + 10 * d;
            float pillH = 16 * d;
            float pillR = w - rowPad - 10 * d;
            chip.setColor(t[Ui.C_PRIMARY_CONTAINER]);
            c.drawRoundRect(pillR - pillW, y + 7 * d, pillR, y + 7 * d + pillH,
                    pillH / 2f, pillH / 2f, chip);
            c.drawText(pct, pillR - pillW + 5 * d, y + 7 * d + pillH * 0.7f, small);

            float nameW = pillR - pillW - (rowPad + 14 * d) - 8 * d;
            item.setColor(t[1]);
            c.drawText(ellipsis(row.file.getName(), nameW), rowPad + 14 * d,
                    y + 17 * d, item);

            small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            small.setTextSize(Ui.sp(act, 10));
            c.drawText(Prefs.duration(row.seconds), rowPad + 14 * d, y + 32 * d, small);

            float pL = rowPad + 14 * d;
            float pR = w - rowPad - 14 * d;
            float pT = y + 36 * d;
            float pB = y + 41 * d;
            int trackColor = Ui.withAlpha(t[Ui.C_OUTLINE], 70);
            int fillColor = t[Ui.C_PRIMARY];
            Ui.drawProgressBar(act, c, pL, pT, pR, pB, row.percent / 100f, trackColor, fillColor);
            small.setTextSize(Ui.sp(act, 10.5f));
            c.restore();
            y += rowH;
        }
    }

    private String ellipsis(String s, float width) {
        return Ui.ellipsis(item, s, width);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float d = Ui.unit(act);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                dragged = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = e.getY() - downY;
                if (!dragged && Math.abs(dy) > 6 * d) dragged = true;
                if (dragged) {
                    scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - dy * Prefs.touchGain(act)));
                    downY = e.getY();
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragged = false;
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
    public boolean onBack() {
        act.showLibrary();
        return true;
    }
}
