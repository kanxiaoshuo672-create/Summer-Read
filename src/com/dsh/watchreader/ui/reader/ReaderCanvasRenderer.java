package com.dsh.watchreader.ui.reader;

import com.dsh.watchreader.Block;
import com.dsh.watchreader.Ui;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;

import com.dsh.watchreader.engine.EpubTableLayout;
import com.dsh.watchreader.engine.ReaderChapterLayout;

import java.util.List;

/** Canvas-only rendering helpers for ReaderView. */
final class ReaderCanvasRenderer {
    private final RectF blockRect = new RectF();
    private final Path imageClipPath = new Path();
    private final Paint edgeFade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint imageBackground = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tableFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tableBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cellRect = new RectF();
    private Block labelBlock;
    private float labelMaxWidth = Float.NaN;
    private float labelPaintSize = Float.NaN;
    private boolean labelEllipsis;
    private String labelShown = "";
    private String markerText;
    private float markerSize = Float.NaN;
    private float markerWidth;

    // 上下渐隐的 Shader 按颜色复用：滚动时颜色只在边界附近变化，其余帧直接命中缓存。
    private LinearGradient topShader;
    private int topShaderColor;
    private float topShaderFrom;
    private float topShaderTo;
    private LinearGradient bottomShader;
    private int bottomShaderColor;
    private float bottomShaderFrom;
    private float bottomShaderTo;

    void drawBody(ReaderView view, Canvas canvas, int[] colors, float unit, int padX, int padTop,
                  int padBottom, int contentW, int contentH, float scrollY, int maxScroll,
                  float fadeAlpha, ReaderChapterLayout layout, TextPaint small, TextPaint label,
                  Paint panelPaint) {
        drawBody(view, canvas, colors, unit, padX, padTop, padBottom, contentW, contentH,
                scrollY, maxScroll, fadeAlpha, layout, small, label, panelPaint, true);
    }

    /** Renders one bitmap-sized body tile; screen-space edge fading stays in ReaderView. */
    void drawTileBody(ReaderView view, Canvas canvas, int[] colors, float unit, int padX,
                      int contentW, int contentH, int tileTop, ReaderChapterLayout layout,
                      TextPaint small, TextPaint label, Paint panelPaint) {
        drawBody(view, canvas, colors, unit, padX, 0, 0, contentW, contentH,
                tileTop, 0, 1f, layout, small, label, panelPaint, false);
    }

    private void drawBody(ReaderView view, Canvas canvas, int[] colors, float unit, int padX, int padTop,
                          int padBottom, int contentW, int contentH, float scrollY, int maxScroll,
                          float fadeAlpha, ReaderChapterLayout layout, TextPaint small, TextPaint label,
                          Paint panelPaint, boolean drawEdges) {
        if (layout == null) return;
        List<Block> blocks = layout.blocks;
        int layer = fadeAlpha < 0.999f
                ? canvas.saveLayerAlpha(0, 0, view.getWidth(), view.getHeight(), (int) (fadeAlpha * 255)) : -1;
        canvas.save();
        canvas.clipRect(padX, padTop, padX + contentW, padTop + contentH);
        int first = layout.findFirst(scrollY);
        for (int i = first; i < blocks.size(); i++) {
            float y = padTop + layout.top(i) - scrollY;
            if (y > padTop + contentH) break;
            Block block = blocks.get(i);
            if (block.type == Block.TEXT || block.type == Block.HEADING) {
                if (block.layout != null) {
                    canvas.save();
                    canvas.translate(padX + block.drawLeft, y);
                    block.layout.draw(canvas);
                    canvas.restore();
                    if (block.listMarker != null) {
                        label.setTextSize(11f * unit);
                        label.setTypeface(Ui.BODY_FACE);
                        label.setColor(colors[Ui.C_ON_SURFACE]);
                        String marker = block.listMarker;
                        float right = padX + block.drawLeft - 4f * unit;
                        float baseline = y + block.layout.getLineBaseline(0);
                        canvas.drawText(marker, right - markerWidth(marker, label), baseline, label);
                    }
                }
            } else if (block.type == Block.TABLE) {
                EpubTableLayout table = block.tableLayout;
                if (table != null) {
                    tableBorder.setStyle(Paint.Style.STROKE);
                    tableBorder.setStrokeWidth(Math.max(1f, unit));
                    tableBorder.setColor(Ui.withAlpha(colors[Ui.C_OUTLINE], 130));
                    for (EpubTableLayout.Cell cell : table.getCells()) {
                        if (cell.getHeight() <= 0) continue;
                        float cellTop = y + cell.getY();
                        float cellBottom = cellTop + cell.getHeight();
                        if (cellBottom < padTop || cellTop > padTop + contentH) continue;
                        cellRect.set(
                                padX + cell.getX(), y + cell.getY(),
                                padX + cell.getX() + cell.getWidth(), y + cell.getY() + cell.getHeight()
                        );
                        if (cell.getHeader()) {
                            tableFill.setColor(colors[Ui.C_SURFACE_LOW]);
                            canvas.drawRect(cellRect, tableFill);
                        }
                        canvas.drawRect(cellRect, tableBorder);
                        canvas.save();
                        canvas.translate(cellRect.left + cell.getPaddingX(), cellRect.top + cell.getPaddingY());
                        cell.getLayout().draw(canvas);
                        canvas.restore();
                    }
                }
            } else if (block.type == Block.IMAGE) {
                blockRect.set(padX, y, padX + contentW, y + block.height);
                float radius = 12 * unit;
                if (block.bitmap != null) {
                    canvas.save();
                    imageClipPath.reset();
                    imageClipPath.addRoundRect(blockRect, radius, radius, Path.Direction.CW);
                    canvas.clipPath(imageClipPath);
                    canvas.drawBitmap(block.bitmap, null, blockRect, null);
                    canvas.restore();
                } else {
                    imageBackground.setColor(colors[Ui.C_SURFACE_HIGH]);
                    canvas.drawRoundRect(blockRect, radius, radius, imageBackground);
                }
            } else if (block.type == Block.HR) {
                Ui.drawDivider(view.readerContext(), canvas, padX, y + block.height / 2f, padX + contentW,
                        Ui.withAlpha(colors[Ui.C_OUTLINE], 90));
            } else if (block.type == Block.NAV_PREV || block.type == Block.NAV_NEXT) {
                blockRect.set(padX, y, padX + contentW, y + block.height);
                boolean next = block.type == Block.NAV_NEXT;
                panelPaint.setColor(next ? colors[Ui.C_PRIMARY_CONTAINER] : colors[Ui.C_SURFACE_LOW]);
                float radius = block.height / 2f;
                canvas.drawRoundRect(blockRect, radius, radius, panelPaint);
                label.setTextSize(12.5f * unit);
                label.setTypeface(Ui.LABEL_FACE);
                label.setColor(next ? colors[Ui.C_ON_PRIMARY_CONTAINER] : colors[Ui.C_ON_SURFACE]);
                String shown = labelText(block, label, blockRect.width() - 20 * unit, true, "");
                canvas.drawText(shown, blockRect.centerX() - label.measureText(shown) / 2f,
                        blockRect.centerY() + label.getTextSize() * 0.35f, label);
            } else if (block.type == Block.END) {
                small.setTextSize(11f * unit);
                small.setColor(colors[Ui.C_ON_SURFACE_VARIANT]);
                small.setTypeface(Ui.BODY_FACE);
                String text = labelText(block, small, 0f, false, "— 全书完 —");
                canvas.drawText(text, (view.getWidth() - small.measureText(text)) / 2f,
                        y + block.height / 2f + small.getTextSize() * 0.35f, small);
            }
        }
        if (drawEdges) {
            drawEdgeFade(canvas, colors[Ui.C_BG], unit, padX, padTop, contentW, contentH, scrollY, maxScroll);
        }
        canvas.restore();
        if (layer >= 0) canvas.restoreToCount(layer);
    }

    void drawEdgeFade(Canvas canvas, int background, float unit, int padX, int padTop, int width,
                      int height, float scrollY, int maxScroll) {
        float fadeHeight = Math.min(11 * unit, height * 0.14f);
        if (fadeHeight <= 1f) return;
        int clear = background & 0x00FFFFFF;
        if (scrollY > 1f) {
            int color = Ui.withAlpha(background, Math.round(255 * Math.min(1f, scrollY / (14 * unit))));
            float from = padTop;
            float to = padTop + fadeHeight;
            if (topShader == null || topShaderColor != color || topShaderFrom != from || topShaderTo != to) {
                topShader = new LinearGradient(0, from, 0, to, color, clear, Shader.TileMode.CLAMP);
                topShaderColor = color;
                topShaderFrom = from;
                topShaderTo = to;
            }
            edgeFade.setShader(topShader);
            canvas.drawRect(padX, padTop, padX + width, padTop + fadeHeight, edgeFade);
        }
        if (maxScroll > 1 && scrollY < maxScroll - 1f) {
            int color = Ui.withAlpha(background, Math.round(255 * Math.min(1f, (maxScroll - scrollY) / (14 * unit))));
            float bottom = padTop + height;
            float from = bottom - fadeHeight;
            if (bottomShader == null || bottomShaderColor != color || bottomShaderFrom != from || bottomShaderTo != bottom) {
                bottomShader = new LinearGradient(0, from, 0, bottom, clear, color, Shader.TileMode.CLAMP);
                bottomShaderColor = color;
                bottomShaderFrom = from;
                bottomShaderTo = bottom;
            }
            edgeFade.setShader(bottomShader);
            canvas.drawRect(padX, bottom - fadeHeight, padX + width, bottom, edgeFade);
        }
        edgeFade.setShader(null);
    }

    private String labelText(Block block, TextPaint paint, float maxWidth, boolean ellipsis, String fallback) {
        if (block == labelBlock && Float.floatToIntBits(labelMaxWidth) == Float.floatToIntBits(maxWidth)
                && Float.floatToIntBits(labelPaintSize) == Float.floatToIntBits(paint.getTextSize())
                && labelEllipsis == ellipsis) {
            return labelShown;
        }
        String text = block.text != null ? block.text.toString() : fallback;
        String shown = ellipsis ? Ui.ellipsis(paint, text, maxWidth) : text;
        labelBlock = block;
        labelMaxWidth = maxWidth;
        labelPaintSize = paint.getTextSize();
        labelEllipsis = ellipsis;
        labelShown = shown;
        return shown;
    }

    private float markerWidth(String marker, TextPaint paint) {
        if (marker != null && marker.equals(markerText)
                && Float.floatToIntBits(markerSize) == Float.floatToIntBits(paint.getTextSize())) {
            return markerWidth;
        }
        float value = paint.measureText(marker);
        markerText = marker;
        markerSize = paint.getTextSize();
        markerWidth = value;
        return value;
    }
}
