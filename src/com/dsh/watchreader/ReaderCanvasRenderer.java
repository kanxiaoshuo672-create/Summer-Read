package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;

import com.dsh.watchreader.engine.ReaderChapterLayout;

import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Canvas-only rendering helpers for ReaderView. */
final class ReaderCanvasRenderer {
    private final SimpleClock clock = new SimpleClock();
    private final RectF blockRect = new RectF();
    private final Path imageClipPath = new Path();
    private final Paint edgeFade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint imageBackground = new Paint(Paint.ANTI_ALIAS_FLAG);

    void drawBody(ReaderView view, Canvas canvas, int[] colors, float unit, int padX, int padTop,
                  int padBottom, int contentW, int contentH, float scrollY, int maxScroll,
                  float fadeAlpha, ReaderChapterLayout layout, TextPaint small, TextPaint label,
                  Paint panelPaint) {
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
                Ui.drawDivider(view.readerActivity(), canvas, padX, y + block.height / 2f, padX + contentW,
                        Ui.withAlpha(colors[Ui.C_OUTLINE], 90));
            } else if (block.type == Block.NAV_PREV || block.type == Block.NAV_NEXT) {
                blockRect.set(padX, y, padX + contentW, y + block.height);
                boolean next = block.type == Block.NAV_NEXT;
                panelPaint.setColor(next ? colors[Ui.C_PRIMARY_CONTAINER] : colors[Ui.C_SURFACE_LOW]);
                float radius = Ui.buttonRadius(view.readerActivity(), block.height);
                canvas.drawRoundRect(blockRect, radius, radius, panelPaint);
                label.setTextSize(Ui.sp(view.readerActivity(), 12.5f));
                label.setTypeface(Ui.LABEL_FACE);
                label.setColor(next ? colors[Ui.C_ON_PRIMARY_CONTAINER] : colors[Ui.C_ON_SURFACE]);
                String text = block.text != null ? block.text.toString() : "";
                String shown = Ui.ellipsis(label, text, blockRect.width() - 20 * unit);
                canvas.drawText(shown, blockRect.centerX() - label.measureText(shown) / 2f,
                        blockRect.centerY() + label.getTextSize() * 0.35f, label);
            } else if (block.type == Block.END) {
                small.setTextSize(Ui.sp(view.readerActivity(), 11f));
                small.setColor(colors[Ui.C_ON_SURFACE_VARIANT]);
                small.setTypeface(Ui.BODY_FACE);
                String text = block.text != null ? block.text.toString() : "— 全书完 —";
                canvas.drawText(text, (view.getWidth() - small.measureText(text)) / 2f,
                        y + block.height / 2f + small.getTextSize() * 0.35f, small);
            }
        }
        drawEdgeFade(canvas, colors[0], unit, padX, padTop, contentW, contentH, scrollY, maxScroll);
        canvas.restore();
        if (layer >= 0) canvas.restoreToCount(layer);
    }

    void drawEdgeFade(Canvas canvas, int background, float unit, int padX, int padTop, int width,
                      int height, float scrollY, int maxScroll) {
        float fadeHeight = Math.min(9 * unit, height * 0.12f);
        if (fadeHeight <= 1f) return;
        int clear = background & 0x00FFFFFF;
        if (scrollY > 1f) {
            int color = Ui.withAlpha(background, Math.round(255 * Math.min(1f, scrollY / (12 * unit))));
            edgeFade.setShader(new LinearGradient(0, padTop, 0, padTop + fadeHeight,
                    color, clear, Shader.TileMode.CLAMP));
            canvas.drawRect(padX, padTop, padX + width, padTop + fadeHeight, edgeFade);
        }
        if (maxScroll > 1 && scrollY < maxScroll - 1f) {
            int color = Ui.withAlpha(background, Math.round(255 * Math.min(1f, (maxScroll - scrollY) / (12 * unit))));
            float bottom = padTop + height;
            edgeFade.setShader(new LinearGradient(0, bottom - fadeHeight, 0, bottom,
                    clear, color, Shader.TileMode.CLAMP));
            canvas.drawRect(padX, bottom - fadeHeight, padX + width, bottom, edgeFade);
        }
        edgeFade.setShader(null);
    }

    private static final class SimpleClock {
        private final java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("HH:mm", Locale.US);
        String now() { return format.format(new Date()); }
    }
}
