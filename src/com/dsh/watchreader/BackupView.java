package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.MotionEvent;

/**
 * 阅读时长备份：导出到 Download/SummerRead，或从 JSON 恢复。
 * 手机传书页底部也提供同样的导出/恢复入口。
 */
public class BackupView extends Screen {

    private final Runnable onBack;
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint button = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint statusText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF exportRect = new RectF();
    private final RectF restoreRect = new RectF();
    private final RectF statusRect = new RectF();
    private final RectF backRect = new RectF();
    private final RectF barRect = new RectF();

    private boolean busy;
    private String status = "导出到 Download/SummerRead，或选择备份恢复";
    private long animStart = SystemClock.uptimeMillis();

    public BackupView(MainActivity a, Runnable back) {
        super(a);
        onBack = back;
        title.setTextSize(Ui.headlineSize(a));
        title.setTypeface(Ui.TITLE_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        button.setTextSize(Ui.sp(a, 13));
        button.setTypeface(Ui.LABEL_FACE);
        statusText.setTextSize(Ui.sp(a, 10.5f));
        statusText.setTypeface(Ui.BODY_FACE);
    }

    void onRestored(String message) {
        busy = false;
        status = message;
        invalidate();
    }

    void onMessage(String message) {
        busy = false;
        status = message;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Math.min(Ui.unit(act), getHeight() / 256f);
        float pad = 24 * d;
        float bw = w - 2 * pad;
        exportRect.set(pad, 60 * d, pad + bw, 104 * d);
        restoreRect.set(pad, 110 * d, pad + bw, 154 * d);
        statusRect.set(pad, 160 * d, pad + bw, 198 * d);
        barRect.set(pad + 12 * d, 186 * d, pad + bw - 12 * d, 190 * d);
        backRect.set(w * .23f, h - 54 * d, w * .77f, h - 10 * d);
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Math.min(Ui.unit(act), getHeight() / 256f);
        applyType(d);
        float w = getWidth();
        title.setColor(t[Ui.C_ON_SURFACE]);
        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String h = "阅读备份";
        boolean mi = Ui.isMiuix(act);
        float pad = 24 * d;
        float titleX = mi ? pad : (w - title.measureText(h)) / 2f;
        c.drawText(h, titleX, 32 * d, title);
        String sub = Ui.ellipsis(small, "导出阅读时长 JSON，或从备份恢复", w - 48 * d);
        float subX = mi ? pad : (w - small.measureText(sub)) / 2f;
        c.drawText(sub, subX, 50 * d, small);

        drawButton(c, t, d, exportRect, busy, t[Ui.C_PRIMARY], t[Ui.C_ON_PRIMARY], "导出到下载");
        drawButton(c, t, d, restoreRect, busy, t[Ui.C_SECONDARY_CONTAINER],
                t[Ui.C_ON_SECONDARY_CONTAINER], "从文件恢复");

        card.setColor(Ui.cardHighColor(act, t));
        c.drawRoundRect(statusRect, Ui.cardRadius(act), Ui.cardRadius(act), card);
        statusText.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String show = ellipsis(status, statusRect.width() - 20 * d, statusText);
        c.drawText(show, statusRect.left + 10 * d, statusRect.top + 20 * d, statusText);

        track.setColor(Ui.withAlpha(t[Ui.C_OUTLINE], 60));
        c.drawRoundRect(barRect, 2.5f * d, 2.5f * d, track);
        if (busy) {
            fill.setColor(t[Ui.C_PRIMARY]);
            long now = SystemClock.uptimeMillis();
            float phase = ((now - animStart) % 1400L) / 1400f;
            float seg = barRect.width() * 0.32f;
            float x = barRect.left - seg + (barRect.width() + seg) * phase;
            c.save();
            c.clipRect(barRect);
            c.drawRoundRect(x, barRect.top, x + seg, barRect.bottom, 2.5f * d, 2.5f * d, fill);
            c.restore();
            postInvalidateOnAnimation();
        }

        chip.setColor(t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(backRect, Ui.buttonRadius(act, backRect.height()),
                Ui.buttonRadius(act, backRect.height()), chip);
        button.setColor(t[Ui.C_ON_SECONDARY_CONTAINER]);
        button.setTextSize(12 * d);
        String back = "返回设置";
        c.drawText(back, (w - button.measureText(back)) / 2f,
                backRect.centerY() + button.getTextSize() * 0.35f, button);
    }

    /** Layout shrinks to fit short screens; type must follow the same scale. */
    private void applyType(float d) {
        title.setTextSize((Ui.isMiuix(act) ? 22 : Ui.T_HEADLINE) * d);
        small.setTextSize(10.5f * d);
        button.setTextSize(13 * d);
        statusText.setTextSize(10.5f * d);
    }

    private void drawButton(Canvas c, int[] t, float d, RectF r, boolean disabled,
                            int bg, int fg, String label) {
        if (disabled) {
            chip.setColor(t[Ui.C_SURFACE_HIGH]);
            c.drawRoundRect(r, Ui.buttonRadius(act, r.height()), Ui.buttonRadius(act, r.height()), chip);
            button.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        } else {
            chip.setColor(bg);
            c.drawRoundRect(r, Ui.buttonRadius(act, r.height()), Ui.buttonRadius(act, r.height()), chip);
            button.setColor(fg);
        }
        button.setTextSize(13 * d);
        label = Ui.ellipsis(button, label, r.width() - 24 * d);
        c.drawText(label, (getWidth() - button.measureText(label)) / 2f,
                r.centerY() + button.getTextSize() * 0.35f, button);
    }

    private String ellipsis(String s, float width, TextPaint p) {
        return Ui.ellipsis(p, s, width);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        if (backRect.contains(e.getX(), e.getY())) {
            onBack.run();
            return true;
        }
        if (busy) return true;
        if (exportRect.contains(e.getX(), e.getY())) {
            busy = true;
            animStart = SystemClock.uptimeMillis();
            status = "正在导出阅读时长…";
            invalidate();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String path = null;
                    String error = null;
                    try {
                        path = StatsBackup.exportToDownload(act);
                    } catch (Exception ex) {
                        error = "导出失败：" + (ex.getMessage() == null ? "未知错误" : ex.getMessage());
                    }
                    final String p = path;
                    final String er = error;
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            status = p != null ? "已导出到 " + p : er;
                            invalidate();
                        }
                    });
                }
            }, "export-stats").start();
            return true;
        }
        if (restoreRect.contains(e.getX(), e.getY())) {
            status = "请选择 JSON 备份文件…";
            invalidate();
            act.pickStatsFile();
            return true;
        }
        return true;
    }

    @Override
    public boolean onBack() {
        onBack.run();
        return true;
    }
}
