package com.dsh.watchreader.ui.reader;

/**
 * 阅读页的纯几何计算：内边距、内容区、圆屏弧半径、胶囊点击区域。
 *
 * 不引用 Canvas/Paint/RectF，输入都是像素或 dp 标量，可在 host JVM 直接测试。
 */
final class ReaderGeometry {
    private ReaderGeometry() {
    }

    static final class Metrics {
        final int padX;
        final int padTop;
        final int padBottom;
        final int contentW;
        final int contentH;

        Metrics(int padX, int padTop, int padBottom, int contentW, int contentH) {
            this.padX = padX;
            this.padTop = padTop;
            this.padBottom = padBottom;
            this.contentW = contentW;
            this.contentH = contentH;
        }
    }

    static Metrics metrics(int width, int height, float unit) {
        int padX = (int) (30 * unit);
        int padTop = (int) (44 * unit);
        // Footer reserves the button height, its upper touch slop and the round bezel inset.
        int padBottom = (int) Math.ceil((24 + 8 + 16) * unit);
        int contentW = Math.max(40, width - 2 * padX);
        int contentH = Math.max(40, height - padTop - padBottom);
        return new Metrics(padX, padTop, padBottom, contentW, contentH);
    }

    static float arcRadius(int width, int height, float unit) {
        return Math.min(width, height) / 2f - 2 * unit;
    }

    static float chapterTitleMaxWidth(float arcLength) {
        return Math.max(1f, arcLength * 0.92f);
    }

    static float dragSlopDp(boolean pillDown) {
        return pillDown ? 18f : 8f;
    }

    static boolean inPill(float x, float y, float left, float top, float right, float bottom, float hit) {
        return x > left - hit && x < right + hit && y > top - hit && y < bottom + hit;
    }
}
