package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.MotionEvent;

import java.util.concurrent.CompletableFuture;

/**
 * 从手表文件夹导入书籍：调用系统 SAF 文件夹/文件选择器，复制 .txt/.epub 到书架目录。
 */
public class ImportView extends Screen {

    private final Screen back;
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint button = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint statusText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF folderRect = new RectF();
    private final RectF fileRect = new RectF();
    private final RectF otherRect = new RectF();
    private final RectF statusRect = new RectF();
    private final RectF backRect = new RectF();
    private final RectF barRect = new RectF();

    private boolean busy;
    private CompletableFuture<Boolean> duplicateChoice;
    private CompletableFuture<Boolean> touchedChoice;
    private int done;
    private int total;
    private String status = "多选 TXT / EPUB 后自动导入";
    private String current = "";
    private long animStart = SystemClock.uptimeMillis();

    public ImportView(MainActivity a) {
        this(a, null);
    }

    public ImportView(MainActivity a, Screen backScreen) {
        super(a);
        back = backScreen;
        float d = Ui.unit(a);
        title.setTextSize(Ui.headlineSize(a));
        title.setTypeface(Ui.TITLE_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        button.setTextSize(Ui.sp(a, 13));
        button.setTypeface(Ui.LABEL_FACE);
        statusText.setTextSize(Ui.sp(a, 10.5f));
        statusText.setTypeface(Ui.BODY_FACE);
    }

    void onScanning() {
        busy = true;
        done = 0;
        total = 0;
        current = "";
        status = "正在扫描文件…";
        animStart = SystemClock.uptimeMillis();
        invalidate();
    }

    void onProgress(int done, int total, String name) {
        busy = true;
        this.done = done;
        this.total = total;
        this.current = name == null ? "" : name;
        status = total > 0 ? "正在导入…" : "正在准备…";
        invalidate();
    }

    void onDuplicate(String name, CompletableFuture<Boolean> choice) {
        current = name;
        duplicateChoice = choice;
        Haptics.warning(act);
        invalidate();
    }

    void onFinished(int imported, int skipped) {
        busy = false;
        done = 0;
        total = 0;
        current = "";
        status = "已导入 " + imported + " 本" + (skipped > 0 ? " · 跳过 " + skipped + " 个" : "");
        if (imported > 0) Haptics.success(act); else Haptics.warning(act);
        invalidate();
    }

    void onMessage(String message) {
        duplicateChoice = null;
        touchedChoice = null;
        busy = false;
        done = 0;
        total = 0;
        current = "";
        status = message == null ? "没有可导入的书籍" : message;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Math.min(Ui.unit(act), getHeight() / 256f);
        float pad = 24 * d;
        float bw = w - 2 * pad;
        folderRect.set(pad, 58 * d, pad + bw, 92 * d);
        fileRect.set(pad, 98 * d, pad + bw, 132 * d);
        otherRect.set(pad, 138 * d, pad + bw, 172 * d);
        statusRect.set(pad, 178 * d, pad + bw, 210 * d);
        barRect.set(pad + 12 * d, 202 * d, pad + bw - 12 * d, 206 * d);
        backRect.set(w * .23f, h - 40 * d, w * .77f, h - 8 * d);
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
        boolean duplicate = duplicateChoice != null;
        String h = duplicate ? "书架已有同名书籍" : "导入书籍";
        boolean mi = Ui.isMiuix(act);
        float pad = 24 * d;
        float titleX = mi ? pad : (w - title.measureText(h)) / 2f;
        c.drawText(h, titleX, 32 * d, title);
        String sub = Ui.ellipsis(small, duplicate ? current : "文件夹 / 选择文件 / 其他文件管理器", w - 48 * d);
        float subX = mi ? pad : (w - small.measureText(sub)) / 2f;
        c.drawText(sub, subX, 50 * d, small);

        drawButton(c, t, d, folderRect, busy && !duplicate, t[Ui.C_PRIMARY], t[Ui.C_ON_PRIMARY],
                duplicate ? "跳过这本" : "从文件夹导入");
        drawButton(c, t, d, fileRect, busy && !duplicate, t[Ui.C_SECONDARY_CONTAINER],
                t[Ui.C_ON_SECONDARY_CONTAINER], duplicate ? "保留两本（另存副本）" : "选择文件（可多选）");
        drawButton(c, t, d, otherRect, busy, t[Ui.C_TERTIARY_CONTAINER],
                t[Ui.C_ON_TERTIARY_CONTAINER], "其他文件管理器导入");

        card.setColor(Ui.cardHighColor(act, t));
        c.drawRoundRect(statusRect, Ui.cardRadius(act), Ui.cardRadius(act), card);
        statusText.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String show = busy && total > 0 ? (duplicate ? "等待选择 " : status + " ")
                + (done + 1) + "/" + total + (duplicate ? "" : " · " + current) : status;
        show = ellipsis(show, statusRect.width() - 20 * d, statusText);
        c.drawText(show, statusRect.left + 10 * d, statusRect.top + 20 * d, statusText);

        // 进度：扫描时是不定长滑动条，复制时按文件数
        track.setColor(Ui.withAlpha(t[Ui.C_OUTLINE], 60));
        c.drawRoundRect(barRect, 2.5f * d, 2.5f * d, track);
        if (busy || (done > 0 && total > 0)) {
            fill.setColor(t[Ui.C_PRIMARY]);
            if (total > 0) {
                float r = barRect.left + barRect.width() * Math.min(1f, done / (float) total);
                c.drawRoundRect(barRect.left, barRect.top, Math.max(barRect.left + 2 * d, r),
                        barRect.bottom, 2.5f * d, 2.5f * d, fill);
            } else {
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
        }

        chip.setColor(t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(backRect, Ui.buttonRadius(act, backRect.height()), Ui.buttonRadius(act, backRect.height()), chip);
        button.setColor(t[Ui.C_ON_SECONDARY_CONTAINER]);
        button.setTextSize(12 * d);
        String backLabel = busy ? "取消导入" : (back == null ? "返回书架" : "返回导入");
        c.drawText(backLabel, (w - button.measureText(backLabel)) / 2f,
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
        if (e.getAction() == MotionEvent.ACTION_DOWN) touchedChoice = duplicateChoice;
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        if (backRect.contains(e.getX(), e.getY())) {
            if (busy) act.cancelImport();
            else goBack();
            return true;
        }
        if (duplicateChoice != null) {
            if (touchedChoice != duplicateChoice) return true;
            boolean keep = fileRect.contains(e.getX(), e.getY());
            if (keep || folderRect.contains(e.getX(), e.getY())) {
                CompletableFuture<Boolean> choice = duplicateChoice;
                duplicateChoice = null;
                choice.complete(keep);
                invalidate();
            }
            return true;
        }
        if (busy) return true;
        if (folderRect.contains(e.getX(), e.getY())) {
            act.pickFolder();
            return true;
        }
        if (fileRect.contains(e.getX(), e.getY())) {
            act.pickFiles();
            return true;
        }
        if (otherRect.contains(e.getX(), e.getY())) {
            act.pickOtherFiles();
            return true;
        }
        return true;
    }

    private void goBack() {
        if (back != null) act.setScreen(back);
        else act.showLibrary();
    }

    @Override
    public boolean onBack() {
        goBack();
        return true;
    }
}
