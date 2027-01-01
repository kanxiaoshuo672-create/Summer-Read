package com.dsh.watchreader.ui.reader;

import com.dsh.watchreader.Ui;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 阅读页的 chrome 绘制：圆屏上缘章节名、左右侧进度/时间、底部自动滚屏胶囊、
 * 排版中/失败提示。
 *
 * 只读状态并绘制，不修改阅读进度，也不触发持久化。自动滚屏期间这里每帧都会被
 * 调用一次，所以章节名、时间文案和胶囊几何都按输入缓存，避免每帧重新测量/格式化。
 */
final class ReaderChromeRenderer {
    private final Context act;
    private final Path arcPath = new Path();
    private final RectF arcRect = new RectF();
    private final PathMeasure arcMeasure = new PathMeasure();
    private final TextPaint arcPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pillRect = new RectF();
    /** 目录快滑撤销胶囊：原位复用自动滚屏胶囊槽位，并与合集「下一本」按钮避让。 */
    private final RectF originRect = new RectF();
    private final Paint originBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint originOutline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint originText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillOutline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nextBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint nextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);

    private float arcLength;

    // 章节名缓存：同一章、同一缩放下只做一次省略与测量。
    private String titleHead;
    private float titleUnit = -1f;
    private float titleArcLength = -1f;
    private String titleShown = "";
    private float titleWidth;

    // 胶囊缓存：几何与文案只在速度/尺寸/自动状态变化时重建。
    private boolean pillBuilt;
    private boolean pillAuto;
    private int pillSpeed;
    private int pillWidthPx;
    private int pillHeightPx;
    private int pillPadBottom;
    private float pillUnit = -1f;
    private String pillLabel = "";
    private float pillTextWidth;
    private float pillTextSize;
    private float pillCenterY;
    private float pillRadius;
    private float pillIconX;
    private float pillIconSize;
    private float pillTextX;
    private boolean originBuilt;
    private int originWidthPx;
    private int originHeightPx;
    private int originPadBottom;
    private float originUnit = -1f;
    private float originPillCenterY = -1f;
    private float originPillWidth = -1f;
    private float originPillHeight = -1f;
    private float originNextTop = -1f;
    private float originNextBottom = -1f;
    private boolean originNextShown;
    private String originLabel = "";
    private String originShown = "";
    private float originTextSize;
    private float originTextX;
    private float originTextY;
    private float originRadius;
    // 自动滚屏胶囊在激活/收起时做 180ms 的轻微缩放与淡入，避免状态硬切。
    private long pillTransitionStart;
    private static final long PILL_TRANSITION_MS = 180L;

    // 侧边时间缓存：按分钟更新，不再每帧走一遍 SimpleDateFormat。
    private long clockMinute = -1L;
    private String clockText = "";
    // 百分比文案按整数百分比缓存，滚动时同一百分比内的帧不再重复分配字符串。
    private int percentValue = -1;
    private String percentText = "0%";

    ReaderChromeRenderer(Context act) {
        this.act = act;
        arcPaint.setTypeface(Ui.TITLE_FACE);
        nextPaint.setTypeface(Ui.LABEL_FACE);
        originText.setTypeface(Ui.LABEL_FACE);
        originText.setTextAlign(Paint.Align.CENTER);
        originOutline.setStyle(Paint.Style.STROKE);
        nextPaint.setTextAlign(Paint.Align.CENTER);
        try {
            arcPaint.setLetterSpacing(0.08f);
        } catch (Exception ignored) {
            // 旧设备可能不支持 letterSpacing；保持默认字距即可。
        }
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
        titleArcLength = -1f;
    }

    /** 沿圆屏上缘弧线绘制章节名，宽度按弧长收敛，避免长标题溢出弧线。 */
    void drawChapterTitle(Canvas canvas, int[] colors, float unit, String head) {
        float textSize = 11.5f * unit;
        arcPaint.setTextSize(textSize);
        if (!head.equals(titleHead) || unit != titleUnit || arcLength != titleArcLength) {
            float maxWidth = ReaderGeometry.chapterTitleMaxWidth(arcLength);
            titleShown = Ui.ellipsis(arcPaint, head, maxWidth);
            titleWidth = arcPaint.measureText(titleShown);
            titleHead = head;
            titleUnit = unit;
            titleArcLength = arcLength;
        }
        // 章节名是方向提示，不是正文；保持低饱和，但浅色主题仍须达到 AA。
        arcPaint.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], Ui.TEXT_SECONDARY_ALPHA));
        canvas.drawTextOnPath(titleShown, arcPath, Math.max(0f, (arcLength - titleWidth) / 2f),
                15 * unit, arcPaint);
    }

    void drawSide(Canvas canvas, int[] colors, float unit, int width, int height, int percent, TextPaint small) {
        float centerX = width / 2f;
        float centerY = height / 2f;
        // 弧边辅助信息再加宽 1.4 unit；低 DPI 下也不贴物理圆边，同时把字号降到 10。
        float radius = Math.min(width, height) / 2f - 10.2f * unit;
        small.setTextSize(10f * unit);
        small.getFontMetrics(fontMetrics);
        float center = ((fontMetrics.descent - fontMetrics.ascent) / 2f) - fontMetrics.descent;
        float step = (10f * unit * 1.05f) / radius;

        if (percent != percentValue) {
            percentValue = percent;
            percentText = percent + "%";
        }
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], Ui.TEXT_SECONDARY_ALPHA));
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

        String time = clockText();
        small.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], Ui.TEXT_SECONDARY_ALPHA));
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
        small.setTextSize(10.5f * unit);
    }

    /** 只刷新自动滚屏胶囊几何；返回原位覆盖时用它保持 pillRect 槽位，不画底层像素。 */
    void layoutPill(boolean auto, int speed, int width, int height, int padBottom,
                    float unit, TextPaint small) {
        boolean stateChanged = pillBuilt && pillAuto != auto;
        if (!pillBuilt || pillAuto != auto || pillSpeed != speed || pillWidthPx != width
                || pillHeightPx != height || pillPadBottom != padBottom || pillUnit != unit) {
            buildPill(auto, speed, width, height, padBottom, unit, small);
        }
        if (stateChanged) pillTransitionStart = SystemClock.uptimeMillis();
    }

    void drawPill(Canvas canvas, int[] colors, float unit, boolean auto, int speed,
                  int width, int height, int padBottom, TextPaint small, Paint panelPaint) {
        layoutPill(auto, speed, width, height, padBottom, unit, small);
        if (auto) {
            panelPaint.setColor(colors[Ui.C_PRIMARY_CONTAINER]);
            small.setColor(colors[Ui.C_ON_PRIMARY_CONTAINER]);
            pillOutline.setColor(Ui.withAlpha(colors[Ui.C_PRIMARY], Ui.OUTLINE_STRONG));
        } else {
            panelPaint.setColor(Ui.withAlpha(colors[Ui.C_SURFACE_HIGH], 218));
            small.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 218));
            pillOutline.setColor(Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER));
        }
        small.setTextSize(pillTextSize);
        pillOutline.setStyle(Paint.Style.STROKE);
        pillOutline.setStrokeWidth(Math.max(1f, 0.7f * unit));
        float elapsed = pillTransitionStart == 0L ? PILL_TRANSITION_MS
                : Math.min(PILL_TRANSITION_MS, SystemClock.uptimeMillis() - pillTransitionStart);
        float progress = elapsed / (float) PILL_TRANSITION_MS;
        int baseTextAlpha = (small.getColor() >>> 24) & 0xFF;
        if (progress < 1f) {
            // 只做轻微缩放和透明度过渡，不改变最终几何/点击区域。
            float scale = 0.95f + 0.05f * progress;
            canvas.save();
            canvas.scale(scale, scale, width / 2f, pillCenterY);
            float fade = 0.55f + 0.45f * progress;
            panelPaint.setAlpha(Math.round((panelPaint.getColor() >>> 24) * fade));
            pillOutline.setAlpha(Math.round((pillOutline.getColor() >>> 24) * fade));
            small.setAlpha(Math.round(baseTextAlpha * fade));
        }
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, panelPaint);
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillOutline);
        Ui.drawTransportIcon(
                canvas, pillIconX, pillCenterY, pillIconSize, small.getColor(), auto,
                Math.max(1f, 0.7f * unit));
        small.getFontMetrics(fontMetrics);
        canvas.drawText(pillLabel, pillTextX,
                Ui.baseline(fontMetrics.ascent, fontMetrics.descent, pillCenterY), small);
        if (progress < 1f) {
            canvas.restore();
            small.setAlpha(baseTextAlpha);
        }
        small.setTextSize(10.5f * unit);
    }

    /**
     * 合集续读的「下一本」按钮：画在画布上，不再用 MaterialButton 子 View。
     *
     * 子 View + 手动 layout 一旦遇到 requestLayout（setText/切可见性）就会被父布局
     * 按 0×0 重新摆放，表现是闪烁而且点不到；画布版几何只由 ReaderView 计算，
     * 按下态用 primary 反色，点击区域和绘制区域完全一致。
     */
    void drawNext(Canvas canvas, int[] colors, RectF rect, String label, boolean pressed,
                  float textPx, float unit) {
        if (rect.isEmpty() || label.isEmpty()) return;
        nextPaint.setTextSize(textPx);
        float maxText = rect.width() - 24f * unit;
        String text = label;
        if (maxText > 0 && nextPaint.measureText(text) > maxText) {
            text = Ui.ellipsis(nextPaint, text, maxText);
        }
        nextBg.setColor(pressed ? colors[Ui.C_PRIMARY] : colors[Ui.C_PRIMARY_CONTAINER]);
        nextPaint.setColor(pressed ? colors[Ui.C_ON_PRIMARY] : colors[Ui.C_ON_PRIMARY_CONTAINER]);
        float radius = rect.height() / 2f;
        canvas.drawRoundRect(rect, radius, radius, nextBg);
        float baseline = rect.centerY() - (nextPaint.ascent() + nextPaint.descent()) / 2f;
        canvas.drawText(text, rect.centerX(), baseline, nextPaint);
    }

    /**
     * 返回原位胶囊：3.5s 内原位覆盖自动滚屏胶囊，共用同一中心与槽位。
     *
     * 宽度至少覆盖自动滚屏胶囊并容纳完整文案，且留在圆屏安全宽度内；只有与
     * 合集「下一本」按钮相交时才退回空矩形，交给阅读菜单的 ORIGIN 兜底。
     */
    void drawOrigin(Canvas canvas, int[] colors, float unit, int width, int height, int padBottom,
                    RectF nextRect, String label, float alpha) {
        buildOrigin(unit, width, height, padBottom, nextRect, label);
        if (originRect.isEmpty() || alpha <= 0f) return;
        originBg.setColor(Ui.withAlpha(colors[Ui.C_SURFACE_HIGH], 255));
        originOutline.setColor(Ui.withAlpha(colors[Ui.C_PRIMARY], 150));
        originText.setColor(Ui.withAlpha(colors[Ui.C_ON_SURFACE], 235));
        originBg.setAlpha(Math.round(originBg.getAlpha() * alpha));
        originOutline.setAlpha(Math.round(originOutline.getAlpha() * alpha));
        originText.setAlpha(Math.round(originText.getAlpha() * alpha));
        originOutline.setStrokeWidth(Math.max(1f, 0.8f * unit));
        canvas.drawRoundRect(originRect, originRadius, originRadius, originBg);
        canvas.drawRoundRect(originRect, originRadius, originRadius, originOutline);
        canvas.drawText(originShown, originTextX, originTextY, originText);
        originText.setAlpha(255);
    }

    boolean inOrigin(float x, float y, float hit) {
        if (originRect.isEmpty()) return false;
        return x > originRect.left - hit && x < originRect.right + hit
                && y > originRect.top - hit && y < originRect.bottom + hit;
    }

    private void buildOrigin(float unit, int width, int height, int padBottom,
                             RectF nextRect, String label) {
        boolean nextShown = nextRect != null && !nextRect.isEmpty();
        float nextTop = nextShown ? nextRect.top : -1f;
        float nextBottom = nextShown ? nextRect.bottom : -1f;
        float pillCenterYNow = pillRect.centerY();
        float pillWidthNow = pillRect.width();
        float pillHeightNow = pillRect.height();
        if (originBuilt && originWidthPx == width && originHeightPx == height
                && originPadBottom == padBottom && originUnit == unit
                && originPillCenterY == pillCenterYNow && originPillWidth == pillWidthNow
                && originPillHeight == pillHeightNow
                && originNextShown == nextShown && originNextTop == nextTop
                && originNextBottom == nextBottom && originLabel.equals(label)) {
            return;
        }
        originBuilt = true;
        originWidthPx = width;
        originHeightPx = height;
        originPadBottom = padBottom;
        originUnit = unit;
        originPillCenterY = pillCenterYNow;
        originPillWidth = pillWidthNow;
        originPillHeight = pillHeightNow;
        originNextShown = nextShown;
        originNextTop = nextTop;
        originNextBottom = nextBottom;
        originLabel = label == null ? "" : label;
        originRect.setEmpty();
        if (pillRect.isEmpty() || width <= 0 || height <= 0) return;

        float centerX = width / 2f;
        float centerY = pillRect.centerY();
        float heightPx = Math.max(pillRect.height(), 23f * unit);
        float top = centerY - heightPx / 2f;
        float bottom = centerY + heightPx / 2f;
        float inset = Ui.roundScreenInset(width, height, centerY, 6f * unit);
        float available = width - inset * 2f;
        float maxPillWidth = available - 2f * unit;
        if (maxPillWidth < 30f * unit) return;

        originText.setTextSize(10.5f * unit);
        String shown = originLabel;
        float maxText = Math.max(1f, maxPillWidth - 20f * unit);
        if (originText.measureText(shown) > maxText) {
            shown = Ui.ellipsis(originText, shown, maxText);
        }
        float textWidth = originText.measureText(shown);
        float pillWidth = Math.min(
                Math.max(pillRect.width(), textWidth + 20f * unit), maxPillWidth);
        if (pillWidth <= 0f) return;
        originRect.set(centerX - pillWidth / 2f, top, centerX + pillWidth / 2f, bottom);
        if (nextShown && RectF.intersects(originRect, nextRect)) {
            originRect.setEmpty();
            return;
        }
        originShown = shown;
        originTextSize = 10.5f * unit;
        originRadius = heightPx / 2f;
        originTextX = centerX;
        originText.getFontMetrics(fontMetrics);
        originTextY = Ui.baseline(fontMetrics.ascent, fontMetrics.descent, centerY);
        originText.setTextSize(originTextSize);
    }

    private void buildPill(boolean auto, int speed, int width, int height, int padBottom,
                           float unit, TextPaint small) {
        float radius = Math.min(width, height) / 2f;
        float pillHeight = (auto ? 25 : 21) * unit;
        float centerY = height - padBottom + (auto ? 7 : 9) * unit + pillHeight / 2f;
        float deltaY = Math.abs(centerY - height / 2f) + pillHeight / 2f;
        float chord = 2f * (float) Math.sqrt(Math.max(0, radius * radius - deltaY * deltaY));
        float contentMax = Math.max(1, chord - (auto ? 22 : 18) * unit);
        float textSize = 10f * unit;
        small.setTextSize(textSize);
        float iconSize = textSize * .9f;
        float iconGap = 4 * unit;
        float textMax = Math.max(1, contentMax - iconSize - iconGap);
        String label;
        if (auto) {
            label = "自动滚屏 · " + speed + " px/s";
            if (small.measureText(label) > textMax) label = speed + " px/s";
        } else {
            label = "自动滚屏";
        }
        // 宽度不够时只省略文案，不缩小字号，避免文字被挤扁。
        if (small.measureText(label) > textMax) label = Ui.ellipsis(small, label, textMax);
        float textWidth = small.measureText(label);
        float contentWidth = iconSize + iconGap + textWidth;
        float pillWidth = Math.min(
                contentWidth + (auto ? 22 : 18) * unit, Math.max(1, chord - 4 * unit));
        float pillLeft = width / 2f - pillWidth / 2f;
        float groupLeft = width / 2f - contentWidth / 2f;
        pillRect.set(pillLeft, centerY - pillHeight / 2f,
                width / 2f + pillWidth / 2f, centerY + pillHeight / 2f);

        pillBuilt = true;
        pillAuto = auto;
        pillSpeed = speed;
        pillWidthPx = width;
        pillHeightPx = height;
        pillPadBottom = padBottom;
        pillUnit = unit;
        pillLabel = label;
        pillTextWidth = textWidth;
        pillTextSize = textSize;
        pillCenterY = centerY;
        pillRadius = pillHeight / 2f;
        pillIconSize = iconSize;
        pillIconX = groupLeft + iconSize / 2f;
        pillTextX = groupLeft + iconSize + iconGap;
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

    /** 侧边时间按分钟缓存，避免自动滚屏时每帧格式化一次。 */
    private String clockText() {
        long minute = System.currentTimeMillis() / 60000L;
        if (minute != clockMinute) {
            clockMinute = minute;
            clockText = clock.format(new Date());
        }
        return clockText;
    }
}
