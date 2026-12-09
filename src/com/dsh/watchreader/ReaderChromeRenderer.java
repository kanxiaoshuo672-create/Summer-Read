package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.text.TextPaint;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 阅读页的 chrome 绘制：圆屏上缘章节名、左右侧进度/时间、底部自动滚屏胶囊、
 * 排版中/失败提示。
 *
 * 只读状态并绘制，不修改阅读进度，也不触发持久化。
 */
final class ReaderChromeRenderer {
    private final MainActivity act;
    private final Path arcPath = new Path();
    private final RectF arcRect = new RectF();
    private final PathMeasure arcMeasure = new PathMeasure();
    private final TextPaint arcPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pillRect = new RectF();
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);

    private float arcLength;

    ReaderChromeRenderer(MainActivity act) {
        this.act = act;
        arcPaint.setTypeface(Ui.TITLE_FACE);
    }

    void buildArc(int width, int height, float unit) {
        float radius = ReaderGeometry.arcRadius(width, height, unit);
        float centerX = width / 2f;
        float centerY = height / 2f;
        arcRect.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius);
        arcPath.reset();
        arcPath.addArc(arcRect, 195f, 150f);
        arcMeasure.setPath(arcPath, false);
        arcLength = arcMeasure.getLength();
    }

    /** 沿圆屏上缘弧线绘制章节名，宽度按弧长收敛，避免长标题溢出弧线。 */
    void drawChapterTitle(Canvas canvas, int[] colors, float unit, String head) {
        arcPaint.setTextSize(Ui.sp(act, 12f));
        arcPaint.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 210));
        try {
            arcPaint.setLetterSpacing(0.08f);
        } catch (Exception ignored) {
            // 旧设备可能不支持 letterSpacing；保持默认字距即可。
        }
        float maxWidth = ReaderGeometry.chapterTitleMaxWidth(arcLength);
        String shown = Ui.ellipsis(arcPaint, head, maxWidth);
        float textWidth = arcPaint.measureText(shown);
        canvas.drawTextOnPath(shown, arcPath, Math.max(0f, (arcLength - textWidth) / 2f), 16 * unit, arcPaint);
    }

    void drawSide(Canvas canvas, int[] colors, float unit, int width, int height, int percent, TextPaint small) {
        float centerX = width / 2f;
        float centerY = height / 2f;
        float radius = Math.min(width, height) / 2f - 7 * unit;
        Paint.FontMetrics metrics = small.getFontMetrics();
        float center = ((metrics.descent - metrics.ascent) / 2f) - metrics.descent;
        float step = (10.5f * unit * 1.05f) / radius;

        String percentText = percent + "%";
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 205));
        int percentLength = percentText.length();
        for (int i = 0; i < percentLength; i++) {
            double angle = Math.PI - ((i - (percentLength - 1) / 2.0) * step);
            float x = (float) (centerX + radius * Math.cos(angle));
            float y = (float) (centerY + radius * Math.sin(angle));
            canvas.save();
            canvas.translate(x, y);
            canvas.rotate((float) Math.toDegrees(angle) - 90f);
            canvas.drawText(percentText, i, i + 1, 0f, center, small);
            canvas.restore();
        }

        String time = clock.format(new Date());
        small.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 195));
        int timeLength = time.length();
        for (int i = 0; i < timeLength; i++) {
            double angle = (i - (timeLength - 1) / 2.0) * step;
            float x = (float) (centerX + radius * Math.cos(angle));
            float y = (float) (centerY + radius * Math.sin(angle));
            canvas.save();
            canvas.translate(x, y);
            canvas.rotate((float) Math.toDegrees(angle) + 90f);
            float offset = time.charAt(i) == ':' ? -0.5f * unit : 0f;
            canvas.drawText(time, i, i + 1, 0f, center + offset, small);
            canvas.restore();
        }
        small.setTextAlign(Paint.Align.LEFT);
    }

    void drawPill(Canvas canvas, int[] colors, float unit, boolean auto, int speed,
                  int width, int height, int padBottom, TextPaint small, Paint panelPaint) {
        float radius = Math.min(width, height) / 2f;
        float pillHeight = (auto ? 24 : 20) * unit;
        float centerY = height - padBottom + (auto ? 8 : 10) * unit + pillHeight / 2f;
        float deltaY = Math.abs(centerY - height / 2f) + pillHeight / 2f;
        float chord = 2f * (float) Math.sqrt(Math.max(0, radius * radius - deltaY * deltaY));
        float maxText = Math.max(1, chord - 22 * unit);
        String label;
        if (auto) {
            label = "❚❚ 自动滚屏 · " + speed + " px/s";
            small.setTextSize(9.5f * unit);
            if (small.measureText(label) > maxText) label = "❚❚ " + speed + " px/s";
        } else {
            label = "▶ 自动滚屏";
            small.setTextSize(9f * unit);
        }
        // 宽度不够时只省略文案，不缩小字号，避免文字被挤扁。
        if (small.measureText(label) > maxText) label = Ui.ellipsis(small, label, maxText);
        float textWidth = small.measureText(label);
        float pillWidth = Math.min(textWidth + (auto ? 18 : 16) * unit, Math.max(1, chord - 4 * unit));
        pillRect.set(width / 2f - pillWidth / 2f, centerY - pillHeight / 2f,
                width / 2f + pillWidth / 2f, centerY + pillHeight / 2f);
        if (auto) {
            panelPaint.setColor(colors[Ui.C_PRIMARY]);
            small.setColor(colors[Ui.C_ON_PRIMARY]);
        } else {
            panelPaint.setColor(Ui.withAlpha(colors[Ui.C_SURFACE_HIGH], 170));
            small.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 215));
        }
        float pillRadius = Ui.buttonRadius(act, pillHeight);
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, panelPaint);
        canvas.drawText(label, width / 2f - textWidth / 2f, centerY + small.getTextSize() * 0.35f, small);
        small.setTextSize(Ui.sp(act, 10.5f));
    }

    void drawStatus(Canvas canvas, int[] colors, int width, int height, boolean failed, TextPaint small) {
        small.setTextAlign(Paint.Align.CENTER);
        small.setTextSize(Ui.sp(act, 13f));
        small.setColor(colors[Ui.C_ON_SURFACE_VARIANT]);
        canvas.drawText(failed ? "排版失败，点按重试" : "正在排版…", width / 2f, height / 2f, small);
        small.setTextAlign(Paint.Align.LEFT);
    }

    boolean inPill(float x, float y, float hit) {
        return ReaderGeometry.inPill(x, y, pillRect.left, pillRect.top, pillRect.right, pillRect.bottom, hit);
    }
}
